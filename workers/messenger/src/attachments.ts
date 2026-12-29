import { Buffer } from "node:buffer";
import type { Context } from "hono";
import { can, type Principal } from "./auth";
import { ApiError, listLines } from "./core";
import { now, type AppEnv } from "./lib";

/** A picture or another file of a message, as the API shows it. */
export interface Attachment {
	id: string;
	type: string;
	name: string | null;
	/** 0 while it is `waiting`. */
	size: number;
	/** `waiting`: the phone hasn't brought it yet. `gone`: only the phone has it. */
	state: "waiting" | "stored" | "gone";
}

/** What a phone says about a message's file when it uploads the message. */
export interface UploadedAttachment {
	type?: unknown;
	name?: unknown;
}

type Row = Attachment & { device_id: string | null; local_id: number | null; outbox_id: string | null; user_id: number | null; n: number; date: number };

/** Of one file. Networks take MMS of 1 to 3 MB; phones make what is sent smaller. */
export const MAX_FILE = 10 * 1024 * 1024;
/** In one message to send. */
export const MAX_PICTURES = 5;
const MAX_PER_MESSAGE = 25;
/** Of all files together: a free D1 database holds 500 MB, and base64 takes a third more. The oldest give way. */
export const STORE = { max: 250 * 1024 * 1024 };
const PIECE = 900_000;
const DAY = 24 * 3_600_000;

/** Types that are shown in place. Everything else is only ever a download: this is the origin people are signed in to. */
const SHOWN = new Set(["image/jpeg", "image/png", "image/gif", "image/webp"]);

const shown = (r: Row): Attachment => ({ id: r.id, type: r.type, name: r.name, size: r.size, state: r.state });

// ---------- Files ----------

/** What a picture is, by its first bytes: what its sender says about it isn't trusted. */
function pictureType(b: Uint8Array): string | null {
	const at = (i: number, ...bytes: number[]) => bytes.every((v, k) => b[i + k] === v);
	if (at(0, 0xff, 0xd8, 0xff)) return "image/jpeg";
	if (at(0, 0x89, 0x50, 0x4e, 0x47)) return "image/png";
	if (at(0, 0x47, 0x49, 0x46, 0x38)) return "image/gif";
	if (at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)) return "image/webp";
	return null;
}

/** The request's body as it is; 413 as soon as it is too large. */
export async function readFile(c: Context): Promise<Uint8Array> {
	const tooLarge = () => new ApiError(413, `At most ${MAX_FILE / 1024 / 1024} MB`);
	if (Number(c.req.header("content-length")) > MAX_FILE) throw tooLarge();
	const pieces: Uint8Array[] = [];
	let size = 0;
	if (c.req.raw.body) {
		for await (const piece of c.req.raw.body as unknown as AsyncIterable<Uint8Array>) {
			size += piece.length;
			if (size > MAX_FILE) throw tooLarge();
			pieces.push(piece);
		}
	}
	if (!size) throw new ApiError(400, "Expected the file as the request's body");
	const all = new Uint8Array(size);
	let at = 0;
	for (const piece of pieces) {
		all.set(piece, at);
		at += piece.length;
	}
	return all;
}

/** One piece after the other, so that only one is in memory twice. */
async function keepData(env: AppEnv, id: string, file: Uint8Array) {
	await env.DB.prepare("DELETE FROM messenger_attachment_data WHERE id = ?").bind(id).run();
	for (let n = 0; n * PIECE < file.length; n++) {
		await env.DB.prepare("INSERT OR REPLACE INTO messenger_attachment_data (id, n, data) VALUES (?, ?, ?)")
			.bind(id, n, Buffer.from(file.subarray(n * PIECE, (n + 1) * PIECE)).toString("base64"))
			.run();
	}
}

/** Deletes the files of the attachments that match `where`, which are then `gone`. */
const dropFiles = (env: AppEnv, where: string, ...binds: unknown[]) => [
	env.DB.prepare(`DELETE FROM messenger_attachment_data WHERE id IN (SELECT id FROM messenger_attachments WHERE ${where})`).bind(...binds),
	env.DB.prepare(`UPDATE messenger_attachments SET state = 'gone' WHERE ${where}`).bind(...binds),
];

/** The files as a response. */
function fileResponse(env: AppEnv, r: Row): Response {
	let n = 0;
	const stream = new ReadableStream<Uint8Array>({
		async pull(out) {
			const row = await env.DB.prepare("SELECT data FROM messenger_attachment_data WHERE id = ? AND n = ?").bind(r.id, n++).first<{ data: string }>();
			if (row) out.enqueue(Buffer.from(row.data, "base64"));
			else out.close();
		},
	});
	const show = SHOWN.has(r.type);
	return new Response(stream, {
		headers: {
			"content-type": show ? r.type : "application/octet-stream",
			"content-disposition": show ? "inline" : `attachment; filename="${(r.name ?? "file").replace(/[^\w.-]/g, "_")}"`,
			"x-content-type-options": "nosniff",
			"content-security-policy": "default-src 'none'; sandbox",
			// The person's own browser may keep it for a while; nobody in between.
			"cache-control": "private, max-age=3600",
		},
	});
}

const stored = (row: Row | null): Row => {
	if (!row) throw new ApiError(404, "Not found");
	if (row.state !== "stored") throw new ApiError(404, row.state === "waiting" ? "The phone hasn't brought it yet" : "It is only on the phone");
	return row;
};

// ---------- Reading ----------

/** The attachments of messages ("<device>:<local id>") or of waiting ones (outbox ids), by those ids. */
export async function attachmentsOf(env: AppEnv, kind: "message" | "outbox", ids: string[]): Promise<Map<string, Attachment[]>> {
	const by = new Map<string, Attachment[]>();
	if (!ids.length) return by;
	const { results } = await (kind === "message"
		? env.DB.prepare(
				`SELECT a.*, a.device_id || ':' || a.local_id AS of FROM json_each(?) j
				 JOIN messenger_attachments a ON a.device_id = j.value ->> 0 AND a.local_id = j.value ->> 1 ORDER BY a.n`,
			).bind(JSON.stringify(ids.map((id) => [id.slice(0, id.lastIndexOf(":")), Number(id.slice(id.lastIndexOf(":") + 1))])))
		: env.DB.prepare("SELECT *, outbox_id AS of FROM messenger_attachments WHERE outbox_id IN (SELECT value FROM json_each(?)) ORDER BY n").bind(JSON.stringify(ids))
	).all<Row & { of: string }>();
	for (const r of results) by.set(r.of, [...(by.get(r.of) ?? []), shown(r)]);
	return by;
}

/** A file for somebody who can read its line, or who uploaded it. */
export async function download(env: AppEnv, p: Principal, id: string): Promise<Response> {
	const row = await env.DB.prepare(
		`SELECT a.*, COALESCE(m.line_id, o.line_id) AS line_id FROM messenger_attachments a
		 LEFT JOIN messenger_messages m ON m.device_id = a.device_id AND m.local_id = a.local_id
		 LEFT JOIN messenger_outbox o ON o.id = a.outbox_id WHERE a.id = ?`,
	)
		.bind(id)
		.first<Row & { line_id: number | null }>();
	const allowed = row && ((row.user_id !== null && row.user_id === p.user.id) || (row.line_id !== null && can(p, row.line_id, "read")));
	return fileResponse(env, stored(allowed ? row : null));
}

// ---------- To send ----------

/** Keeps a picture for a message that is sent next. */
export async function uploadPicture(env: AppEnv, p: Principal, file: Uint8Array) {
	if (!(await listLines(env, p)).some((l) => l.perms.send)) throw new ApiError(403, "Needs the send permission on a line");
	if (file.length > MAX_FILE) throw new ApiError(413, `At most ${MAX_FILE / 1024 / 1024} MB`);
	const type = pictureType(file);
	if (!type) throw new ApiError(415, "Only JPEG, PNG, GIF and WebP pictures can be sent");
	const t = now();
	// What never went with a message, and what failed long ago.
	const old = `device_id IS NULL AND ((outbox_id IS NULL AND date < ${t - DAY}) OR (state = 'stored' AND date < ${t - 7 * DAY}))`;
	await env.DB.batch([
		env.DB.prepare(`DELETE FROM messenger_attachment_data WHERE id IN (SELECT id FROM messenger_attachments WHERE ${old})`),
		env.DB.prepare(`DELETE FROM messenger_attachments WHERE outbox_id IS NULL AND ${old}`),
		env.DB.prepare(`UPDATE messenger_attachments SET state = 'gone' WHERE ${old}`),
	]);
	const waiting = await env.DB.prepare("SELECT COUNT(*) AS n FROM messenger_attachments WHERE user_id = ? AND outbox_id IS NULL").bind(p.user.id).first<{ n: number }>();
	if (waiting!.n >= 50) throw new ApiError(429, "Too many pictures that weren't sent");
	const id = crypto.randomUUID();
	await makeRoom(env, file.length, t);
	await env.DB.prepare("INSERT INTO messenger_attachments (id, user_id, type, size, state, date) VALUES (?, ?, ?, ?, 'waiting', ?)").bind(id, p.user.id, type, file.length, t).run();
	await keepData(env, id, file);
	await env.DB.prepare("UPDATE messenger_attachments SET state = 'stored' WHERE id = ?").bind(id).run();
	return { id, type, size: file.length };
}

/** Checks the uploaded pictures a message is to be sent with; the statements put them into it. */
export async function picturesFor(env: AppEnv, p: Principal, ids: unknown, outboxId: string): Promise<D1PreparedStatement[]> {
	if (ids === undefined || ids === null) return [];
	if (!Array.isArray(ids) || !ids.every((i) => typeof i === "string")) throw new ApiError(400, "attachments must be the ids of uploaded pictures");
	const unique = [...new Set(ids as string[])];
	if (unique.length > MAX_PICTURES) throw new ApiError(400, `At most ${MAX_PICTURES} pictures in one message`);
	const { results } = await env.DB.prepare(
		"SELECT id FROM messenger_attachments WHERE id IN (SELECT value FROM json_each(?)) AND user_id = ? AND outbox_id IS NULL AND state = 'stored'",
	)
		.bind(JSON.stringify(unique), p.user.id)
		.all<{ id: string }>();
	if (results.length !== unique.length) throw new ApiError(400, "Upload the pictures first: POST /api/v1/attachments");
	return unique.map((id, n) => env.DB.prepare("UPDATE messenger_attachments SET outbox_id = ?, n = ? WHERE id = ? AND outbox_id IS NULL").bind(outboxId, n, id));
}

/** Once a message is sent, the phone uploads it with its pictures: the ones it was sent with aren't needed any more. */
export const forgetSent = (env: AppEnv, outboxId: string) => env.DB.batch(dropFiles(env, "outbox_id = ?", outboxId));

/** What a phone writes for a message that was sent with this many pictures (Android: mmsSummary). */
export const sentAs = (pictures: number, body: string) =>
	[pictures ? (pictures === 1 ? "Picture" : `${pictures} pictures`) : "", body.trim()].filter(Boolean).join("\n");

// ---------- From the phones ----------

const clean = (a: UploadedAttachment) => ({
	type: typeof a?.type === "string" && /^[\w.+-]+\/[\w.+*-]+$/.test(a.type) ? a.type.toLowerCase().slice(0, 100) : "application/octet-stream",
	name: typeof a?.name === "string" && a.name ? a.name.slice(0, 200) : null,
});

/** A phone's messages have exactly these files now. Those it said before stay; one that came anew is asked for. Returns whether anything changed. */
export async function keepAttachments(env: AppEnv, deviceId: string, messages: { localId: number; date: number; attachments?: unknown }[]): Promise<boolean> {
	const { results } = await env.DB.prepare(
		"SELECT * FROM messenger_attachments WHERE device_id = ? AND local_id IN (SELECT value FROM json_each(?)) ORDER BY n",
	)
		.bind(deviceId, JSON.stringify(messages.map((m) => m.localId)))
		.all<Row>();
	const known = new Map<number, Row[]>();
	for (const r of results) known.set(r.local_id!, [...(known.get(r.local_id!) ?? []), r]);
	const sign = (date: number, list: { type: string; name: string | null }[]) => JSON.stringify(list.length ? [date, list.map((a) => [a.type, a.name])] : null);
	const changed: number[] = [];
	const rows: unknown[][] = [];
	for (const m of messages) {
		const list = Array.isArray(m.attachments) ? m.attachments.slice(0, MAX_PER_MESSAGE).map(clean) : [];
		const before = known.get(m.localId) ?? [];
		if (sign(m.date, list) === sign(before[0]?.date ?? 0, before)) continue;
		changed.push(m.localId);
		list.forEach((a, n) => rows.push([crypto.randomUUID(), m.localId, n, a.type, a.name, m.date]));
	}
	if (!changed.length) return false;
	const old = "device_id = ?1 AND local_id IN (SELECT value FROM json_each(?2))";
	await env.DB.batch([
		env.DB.prepare(`DELETE FROM messenger_attachment_data WHERE id IN (SELECT id FROM messenger_attachments WHERE ${old})`).bind(deviceId, JSON.stringify(changed)),
		env.DB.prepare(`DELETE FROM messenger_attachments WHERE ${old}`).bind(deviceId, JSON.stringify(changed)),
		env.DB.prepare(
			`INSERT INTO messenger_attachments (id, device_id, local_id, n, type, name, state, date)
			 SELECT value ->> 0, ?1, value ->> 1, value ->> 2, value ->> 3, value ->> 4, 'waiting', value ->> 5 FROM json_each(?2)`,
		).bind(deviceId, JSON.stringify(rows)),
	]);
	return true;
}

/** What this phone is still to bring, newest first. */
export async function wanted(env: AppEnv, deviceId: string) {
	const { full, oldest } = await room(env, 0);
	// Older than what is kept already: there is no room for it.
	if (full && oldest !== null) await env.DB.prepare("UPDATE messenger_attachments SET state = 'gone' WHERE device_id = ? AND state = 'waiting' AND date <= ?").bind(deviceId, oldest).run();
	const { results } = await env.DB.prepare(
		"SELECT id, local_id AS localId, n FROM messenger_attachments WHERE device_id = ? AND state = 'waiting' ORDER BY date DESC, local_id, n LIMIT 50",
	)
		.bind(deviceId)
		.all<{ id: string; localId: number; n: number }>();
	return results;
}

/** The phone brings a file. Returns the line it is on, or null when it isn't asked for (any more). */
export async function bring(env: AppEnv, deviceId: string, id: string, file: Uint8Array | null): Promise<number | null> {
	const row = await env.DB.prepare(
		`SELECT a.date, m.line_id FROM messenger_attachments a JOIN messenger_messages m ON m.device_id = a.device_id AND m.local_id = a.local_id
		 WHERE a.id = ? AND a.device_id = ? AND a.state = 'waiting'`,
	)
		.bind(id, deviceId)
		.first<{ date: number; line_id: number }>();
	if (!row) return null;
	const keep = file !== null && (await makeRoom(env, file.length, row.date));
	if (keep) await keepData(env, id, file);
	// Only if the message still has it: otherwise its data goes again.
	const r = await env.DB.prepare("UPDATE messenger_attachments SET state = ?, size = COALESCE(?, size) WHERE id = ?").bind(keep ? "stored" : "gone", file?.length ?? null, id).run();
	if (!r.meta.changes) await env.DB.prepare("DELETE FROM messenger_attachment_data WHERE id = ?").bind(id).run();
	return row.line_id;
}

/** The files of messages this phone is to send. */
export async function downloadToSend(env: AppEnv, deviceId: string, id: string): Promise<Response> {
	const row = await env.DB.prepare(
		`SELECT a.* FROM messenger_attachments a JOIN messenger_outbox o ON o.id = a.outbox_id JOIN messenger_lines l ON l.id = o.line_id
		 WHERE a.id = ? AND l.device_id = ?`,
	)
		.bind(id, deviceId)
		.first<Row>();
	return fileResponse(env, stored(row));
}

/** A phone that is removed brings nothing any more. */
export const nothingMoreFrom = (env: AppEnv, deviceId: string) =>
	env.DB.prepare("UPDATE messenger_attachments SET state = 'gone' WHERE device_id = ? AND state = 'waiting'").bind(deviceId);

// ---------- Room ----------

async function room(env: AppEnv, size: number) {
	const r = await env.DB.prepare("SELECT COALESCE(SUM(size), 0) AS used, MIN(date) AS oldest FROM messenger_attachments WHERE state = 'stored'").first<{ used: number; oldest: number | null }>();
	return { full: r!.used + size > STORE.max * 0.98, over: r!.used + size - STORE.max, oldest: r!.oldest };
}

/** Lets the files of older messages go until `size` more fit. False when all that is kept is newer than `date`. */
async function makeRoom(env: AppEnv, size: number, date: number): Promise<boolean> {
	let { over } = await room(env, size);
	if (over <= 0) return true;
	const { results } = await env.DB.prepare("SELECT id, size FROM messenger_attachments WHERE state = 'stored' AND device_id IS NOT NULL AND date < ? ORDER BY date LIMIT 500")
		.bind(date)
		.all<{ id: string; size: number }>();
	const go: string[] = [];
	for (const r of results) {
		if (over <= 0) break;
		go.push(r.id);
		over -= r.size;
	}
	if (over > 0) return false;
	await env.DB.batch(dropFiles(env, "id IN (SELECT value FROM json_each(?))", JSON.stringify(go)));
	return true;
}
