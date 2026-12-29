import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { endLive } from "@coco/live";
import { connectSocket, parsePushRegistration, TRANSPORTS } from "@coco/push";
import { readJsonObject } from "@coco/worker-kit";
import { saveSettings } from "@coco/worker-kit/settings";
import { Hono } from "hono";
import { attachmentsOf, bring, downloadToSend, forgetSent, keepAttachments, readFile, sentAs, wanted } from "./attachments";
import { APP, principalFor, type Principal } from "./auth";
import { emptyTrash, markReadUpTo, notifyIncoming } from "./core";
import { addressKey, now, type AppEnv } from "./lib";
import { endPushOf, pushRows, setPush } from "./push";
import { searchText } from "./search";
import { background, saveBackground } from "./backgrounds";
import { showLines, showLinesOf, tellUser } from "./tell";

type Vars = { identity: Identity; p: Principal; deviceId: string };

export interface UploadedMessage {
	localId: number;
	threadId?: number | null;
	subId?: number | null;
	address: string;
	/** Who wrote it, in a group. */
	sender?: string | null;
	body?: string | null;
	type: number;
	date: number;
	read?: boolean;
	/** The phone took it for spam as it arrived. */
	spam?: boolean;
	/** What an MMS has besides its text: [{ type, name }]. The files come after (PUT /attachments/:id). */
	attachments?: unknown;
}

export interface UploadedLine {
	subId: number;
	slot?: number | null;
	number?: string | null;
	carrier?: string | null;
	label?: string | null;
}

const MAX_BATCH = 500;
/** Only messages this fresh buzz the user's other phones (a phone re-uploading its history must not). */
const NOTIFY_WINDOW_MS = 15 * 60_000;

/**
 * Phone-only endpoints (pairing, uploading the SMS store, the outbox). Everything else is /api/v1.
 * A phone signs in to Coco Auth (app "messenger") and sends its access token as a Bearer token. Its device row is
 * found through the token's session id: revoking the session in Coco Auth unpairs the phone. Cookies are not accepted here (phones always use Bearer tokens; this keeps CSRF off the table).
 */
export const deviceApi = new Hono<{ Bindings: AppEnv; Variables: Vars }>();

deviceApi.use("*", async (c, next) => {
	if (!/^Bearer\s+\S/i.test(c.req.header("Authorization") ?? "")) {
		c.header("WWW-Authenticate", 'Bearer realm="coco"');
		return c.json({ error: "unauthenticated" }, 401);
	}
	await next();
});
deviceApi.use("*", cocoAuth({ app: APP }));
deviceApi.use("*", async (c, next) => {
	if (c.var.identity.via !== "session" || c.var.identity.kind === "agent") {
		return c.json({ error: "session_required", message: "Only a signed-in phone can use the device API (not an API key)." }, 403);
	}
	c.set("p", await principalFor(c.env, c.executionCtx, c.var.identity));
	await next();
});

/** The app's stable id for this phone installation (Android: Settings.Secure.ANDROID_ID). */
const INSTALLATION_ID = /^[A-Za-z0-9_-]{16,128}$/;

/**
 * Pair this phone: body { installationId, name, push? } → { deviceId, user: { id, username, kind }, pushTransports }
 * (user.id = the local user id; push as in PUT /push, left as it is when absent). A device is one installation of one
 * user: signing in again on the same phone (a new Coco Auth session) moves the same device row to the new session and
 * ends the previous one, so its lines and messages stay. Another user on the same phone gets a device of their own.
 */
deviceApi.post("/register", async (c) => {
	const body = await c.req.json<{ installationId?: unknown; name?: unknown; push?: unknown }>().catch(() => null);
	if (!body || typeof body !== "object" || Array.isArray(body)) {
		return c.json({ error: "Expected a JSON object { installationId, name, push? }" }, 400);
	}
	if (typeof body.installationId !== "string" || !INSTALLATION_ID.test(body.installationId)) {
		return c.json({ error: "installationId must be 16–128 characters of A-Z, a-z, 0-9, _ and -" }, 400);
	}
	const push = body.push === undefined ? null : parsePushRegistration(body.push);
	const p = c.var.p;
	const installationId = body.installationId;
	const sessionId = c.var.identity.sessionId!;
	const name = ((typeof body.name === "string" && body.name.trim()) || c.var.identity.clientName || "Android phone").slice(0, 100);
	const t = now();
	const find = () =>
		c.env.DB.prepare("SELECT id FROM messenger_devices WHERE user_id = ? AND installation_id = ?").bind(p.user.id, installationId).first<{ id: string }>();
	let device = await find();
	if (!device) {
		const id = crypto.randomUUID();
		await c.env.DB.prepare(
			`INSERT INTO messenger_devices (id, user_id, name, installation_id, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?)
			 ON CONFLICT DO NOTHING`,
		)
			.bind(id, p.user.id, name, installationId, t, t)
			.run();
		device = await find(); // a parallel register of the same installation may have won
		if (!device) return c.json({ error: "Could not register this phone" }, 409);
	}
	// Sign-ins that end here: this phone's previous one, and a row this session registered under another installation id.
	const left = await pushRows(c.env, "(d.id = ?1 AND d.session_id <> ?2) OR (d.id <> ?1 AND d.session_id = ?2)", device.id, sessionId);
	// The phone's previous sign-in ends in Coco Auth too, so its tokens stop working everywhere. Before anything changes
	// here: if Coco Auth can't be reached, registering again still finds it.
	const previous = left.find((d) => d.id === device.id);
	if (previous?.session_id) await c.env.AUTH.logout(previous.session_id);
	// One session is one phone: that other row lets go of it.
	await c.env.DB.batch([
		c.env.DB.prepare("UPDATE messenger_devices SET session_id = NULL, push_transport = 'none', push_token = NULL WHERE session_id = ? AND id <> ?").bind(sessionId, device.id),
		c.env.DB.prepare("UPDATE messenger_devices SET session_id = ?, name = ?, last_seen_at = ? WHERE id = ?").bind(sessionId, name, t, device.id),
		// A push that found the previous session ended a moment ago turned the phone's push off: its choice stays.
		...(previous
			? [c.env.DB.prepare("UPDATE messenger_devices SET push_transport = ?, push_token = ? WHERE id = ?").bind(previous.push_transport, previous.push_token, device.id)]
			: []),
	]);
	await Promise.all(left.map((d) => endPushOf(c.env, d)));
	if (previous?.session_id) await endLive(c.env, p.user.id, previous.session_id);
	if (push) await setPush(c.env, device.id, push);
	return c.json({
		deviceId: device.id,
		user: { id: p.user.id, username: p.user.username, kind: p.user.kind },
		pushTransports: TRANSPORTS,
	});
});

/** Every other device endpoint needs this session's phone to be registered. */
deviceApi.use("*", async (c, next) => {
	const p = c.var.p;
	if (p.client.kind !== "device") {
		return c.json({ error: "device_not_registered", message: "Register this phone first: POST /api/device/register." }, 403);
	}
	c.set("deviceId", p.client.id);
	await next();
});

deviceApi.get("/me", (c) =>
	c.json({ id: c.var.deviceId, name: c.var.p.client.name, user: { id: c.var.p.user.id, username: c.var.p.user.username, kind: c.var.p.user.kind } }),
);

/** How this phone gets its pushes from now on: body { transport: "socket" | "unified" | "none", token? } → { ok, pushTransports }. */
deviceApi.put("/push", async (c) => {
	const push = parsePushRegistration(await readJsonObject(c));
	await setPush(c.env, c.var.deviceId, push);
	return c.json({ ok: true, pushTransports: TRANSPORTS });
});

/** The phone's own push connection (transport "socket"), held by its PushHub object. */
deviceApi.get("/push/socket", async (c) => {
	if (c.req.header("Upgrade")?.toLowerCase() !== "websocket") return c.json({ error: "Expected a WebSocket upgrade" }, 426);
	const row = await c.env.DB.prepare("SELECT push_transport FROM messenger_devices WHERE id = ?").bind(c.var.deviceId).first<{ push_transport: string }>();
	// Nothing would ever arrive here: the phone has to say first that it uses the socket.
	if (row?.push_transport !== "socket") {
		return c.json({ error: "push_not_registered", message: 'Choose this connection first: PUT /api/device/push {"transport":"socket"}.' }, 409);
	}
	return connectSocket(c.env, { id: c.var.deviceId, sessionId: c.var.identity.sessionId! });
});

// ---------- Lines (SIMs) ----------

type LineRow = { id: number; sub_id: number; slot: number | null; number: string | null; carrier: string | null; removed_at: number | null };

async function deviceLines(env: AppEnv, deviceId: string) {
	const { results } = await env.DB.prepare("SELECT id, sub_id, slot, number, carrier, removed_at FROM messenger_lines WHERE device_id = ? ORDER BY slot, id")
		.bind(deviceId)
		.all<LineRow>();
	return results;
}

/** A member's own phone lines are theirs: full access. (The owner can read every line anyway.) */
async function grantOwnLine(env: AppEnv, p: Principal, lineId: number) {
	if (p.user.kind !== "member") return;
	await env.DB.prepare(
		"INSERT INTO messenger_grants (user_id, line_id, can_read, can_send, can_organize) VALUES (?, ?, 1, 1, 1) ON CONFLICT DO NOTHING",
	)
		.bind(p.user.id, lineId)
		.run();
}

/** The phone reports its SIMs. Upserts them; SIMs no longer present leave the sidebar (their history stays). */
deviceApi.post("/lines", async (c) => {
	const body = await c.req.json<{ lines?: UploadedLine[] }>().catch(() => null);
	const lines = (body?.lines ?? []).filter((l) => Number.isInteger(l.subId) && l.subId >= 0).slice(0, 8);
	if (!Array.isArray(body?.lines)) return c.json({ error: "Expected { lines: [{ subId, slot, number, carrier }] }" }, 400);
	const t = now();
	const deviceId = c.var.deviceId;
	let existing = await deviceLines(c.env, deviceId);
	const before = JSON.stringify(existing);
	const unknown = existing.find((l) => l.sub_id === -1);
	// First SIM report from a phone that uploaded messages before it: its "SMS" line becomes the first SIM, keeping history and state.
	if (unknown && lines.length && !existing.some((l) => lines.some((n) => n.subId === l.sub_id))) {
		const first = [...lines].sort((a, b) => (a.slot ?? 99) - (b.slot ?? 99))[0];
		await c.env.DB.prepare("UPDATE messenger_lines SET sub_id = ?, label = NULL, updated_at = ? WHERE id = ?").bind(first.subId, t, unknown.id).run();
	}
	for (const l of lines) {
		await c.env.DB.prepare(
			`INSERT INTO messenger_lines (device_id, sub_id, slot, number, carrier, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)
			 ON CONFLICT (device_id, sub_id) DO UPDATE SET slot = excluded.slot, number = COALESCE(excluded.number, messenger_lines.number),
			   carrier = excluded.carrier, removed_at = NULL, updated_at = excluded.updated_at`,
		)
			.bind(deviceId, l.subId, l.slot ?? null, l.number?.trim() || null, l.carrier?.slice(0, 60) || null, t, t)
			.run();
	}
	existing = await deviceLines(c.env, deviceId);
	if (lines.length) {
		const keep = new Set(lines.map((l) => l.subId));
		const gone = existing.filter((l) => !keep.has(l.sub_id) && l.removed_at === null).map((l) => l.id);
		if (gone.length) {
			await c.env.DB.prepare("UPDATE messenger_lines SET removed_at = ? WHERE id IN (SELECT value FROM json_each(?))").bind(t, JSON.stringify(gone)).run();
		}
	}
	for (const l of existing) await grantOwnLine(c.env, c.var.p, l.id);
	const after = await deviceLines(c.env, deviceId);
	if (JSON.stringify(after) !== before) c.executionCtx.waitUntil(showLinesOf(c.env, deviceId));
	return c.json({ lines: after.filter((l) => l.removed_at === null).map((l) => ({ id: l.id, subId: l.sub_id })) });
});

/** Which line a message belongs to, creating lines for SIMs we haven't seen. */
async function lineResolver(env: AppEnv, p: Principal, deviceId: string) {
	let lines = await deviceLines(env, deviceId);
	return async (subId: number | null | undefined): Promise<number> => {
		const sub = subId === null || subId === undefined || subId < 0 ? -1 : subId;
		const exact = lines.find((l) => l.sub_id === sub);
		if (exact) return exact.id;
		if (sub === -1) {
			const first = lines.find((l) => l.removed_at === null) ?? lines[0];
			if (first) return first.id;
		}
		const t = now();
		await env.DB.prepare(
			"INSERT INTO messenger_lines (device_id, sub_id, created_at, updated_at, removed_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
		)
			// A SIM that only shows up in old messages is history: keep it out of the sidebar.
			.bind(deviceId, sub, t, t, sub === -1 ? null : t)
			.run();
		lines = await deviceLines(env, deviceId);
		const created = lines.find((l) => l.sub_id === sub)!;
		await grantOwnLine(env, p, created.id);
		return created.id;
	};
}

// ---------- Messages ----------

/** Android's Telephony.Sms type of a draft another SMS app left on the phone: not a message. */
const DRAFT = 3;

/** Idempotent upsert of SMS rows from the phone. Spam/trash set in the cloud are kept. */
deviceApi.post("/messages", async (c) => {
	const body = await c.req.json<{ messages?: UploadedMessage[] }>().catch(() => null);
	const messages = body?.messages;
	if (!Array.isArray(messages)) return c.json({ error: "Expected { messages: [...] }" }, 400);
	if (messages.length > MAX_BATCH) return c.json({ error: `At most ${MAX_BATCH} messages per request` }, 413);
	const valid = messages.filter(
		(m) => Number.isInteger(m.localId) && typeof m.address === "string" && (m.sender == null || typeof m.sender === "string") && Number.isInteger(m.type) && m.type !== DRAFT && Number.isFinite(m.date),
	);
	const deviceId = c.var.deviceId;
	const p = c.var.p;
	if (valid.length) {
		const resolve = await lineResolver(c.env, p, deviceId);
		const rows = [];
		for (const m of valid) rows.push({ ...m, key: addressKey(m.address), lineId: await resolve(m.subId) });

		const { results: before } = await c.env.DB.prepare(
			"SELECT local_id, line_id, address_key, body, type, date, read FROM messenger_messages WHERE device_id = ? AND local_id IN (SELECT value FROM json_each(?))",
		)
			.bind(deviceId, JSON.stringify(rows.map((r) => r.localId)))
			.all<{ local_id: number; line_id: number | null; address_key: string; body: string; type: number; date: number; read: number }>();
		const known = new Map(before.map((b) => [b.local_id, b]));

		const t = now();
		// messages.updated_at is when the message's spam/trash flags last changed (it drives /changes), so uploads
		// leave it alone: 0 for a new message that isn't spam, untouched on re-upload.
		const stmt = c.env.DB.prepare(
			`INSERT INTO messenger_messages (device_id, local_id, thread_id, address, address_key, body, type, date, read, line_id, sub_id, updated_at, search, sender, spam)
			 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?15, ?13, ?14, ?16)
			 ON CONFLICT (device_id, local_id) DO UPDATE SET
			   thread_id = excluded.thread_id, address = excluded.address, address_key = excluded.address_key,
			   body = excluded.body, type = excluded.type, date = excluded.date, read = excluded.read,
			   line_id = excluded.line_id, sub_id = excluded.sub_id, search = excluded.search, sender = excluded.sender,
			   deleted = CASE WHEN messenger_messages.date <> excluded.date THEN 0 ELSE messenger_messages.deleted END,
			   spam = CASE WHEN messenger_messages.date <> excluded.date THEN excluded.spam ELSE messenger_messages.spam END,
			   updated_at = CASE WHEN messenger_messages.date <> excluded.date AND (messenger_messages.deleted = 1 OR messenger_messages.spam = 1) THEN ?12 ELSE messenger_messages.updated_at END`,
		);
		// A message that moved to another line (SIMs became known) takes its conversation's per-user state along.
		const moves = new Set<string>();
		for (const r of rows) {
			const old = known.get(r.localId);
			if (old?.line_id && old.line_id !== r.lineId) moves.add(JSON.stringify([old.line_id, r.lineId, r.key]));
		}
		await c.env.DB.batch([
			...rows.map((m) =>
				stmt.bind(deviceId, m.localId, m.threadId ?? null, m.address, m.key, m.body ?? "", m.type, m.date, m.read ? 1 : 0, m.lineId, m.subId ?? null, t, searchText(m.body ?? "", m.address, m.key), m.sender ?? null, m.spam === true ? t : 0, m.spam === true ? 1 : 0),
			),
			...[...moves].map((s) => {
				const [from, to, key] = JSON.parse(s) as [number, number, string];
				return c.env.DB.prepare(
					`INSERT OR IGNORE INTO messenger_conv_state (user_id, line_id, address_key, read_until, starred, archived_at, pinned_at, updated_at)
					 SELECT user_id, ?, address_key, read_until, starred, archived_at, pinned_at, ? FROM messenger_conv_state WHERE line_id = ? AND address_key = ?`,
				).bind(to, t, from, key);
			}),
		]);

		c.executionCtx.waitUntil(emptyTrash(c.env));

		const files = await keepAttachments(c.env, deviceId, valid);

		// What this phone has just shown as read is read for its user (never moves the mark backwards). Only *new* reads
		// count: a message the server already knew as read (a re-upload of the phone's store) must not undo a
		// "mark unread" done elsewhere since.
		// Sending in a conversation also means you've seen it, unless this phone only sent it on behalf of another user
		// (a reply queued in the outbox by an agent or member).
		const newSent = rows.filter((m) => m.type !== 1 && !known.has(m.localId));
		const forOthers = new Set<string>();
		if (newSent.length) {
			const { results: outbox } = await c.env.DB.prepare(
				`SELECT line_id, address_key, body, (SELECT COUNT(*) FROM messenger_attachments a WHERE a.outbox_id = messenger_outbox.id) AS pictures FROM messenger_outbox WHERE device_id = ? AND user_id <> ?
				 AND address_key IN (SELECT value FROM json_each(?))`,
			)
				.bind(deviceId, p.user.id, JSON.stringify([...new Set(newSent.map((m) => m.key))]))
				.all<{ line_id: number | null; address_key: string; body: string; pictures: number }>();
			for (const o of outbox) forOthers.add(JSON.stringify([o.line_id, o.address_key, sentAs(o.pictures, o.body)]));
		}
		const readUpTo = new Map<string, number>();
		for (const m of rows) {
			const old = known.get(m.localId);
			const newlyRead =
				m.type === 1
					? !!m.read && (!old || old.read === 0)
					: !old && !forOthers.has(JSON.stringify([m.lineId, m.key, (m.body ?? "").trim()]));
			if (newlyRead) {
				const k = JSON.stringify([m.lineId, m.key]);
				readUpTo.set(k, Math.max(readUpTo.get(k) ?? 0, m.date));
			}
		}
		let moved = false;
		for (const [k, until] of readUpTo) {
			const [lineId, key] = JSON.parse(k) as [number, string];
			if (await markReadUpTo(c.env, p.user.id, p.user.feedSince, lineId, key, until)) moved = true;
		}
		// The user's other phones apply it too.
		if (moved) c.executionCtx.waitUntil(tellUser(c.env, p.user.id, deviceId));

		// Phones upload what the server has already, too: only what is new or different is worth a look.
		const differs = rows.filter((m) => {
			const old = known.get(m.localId);
			return !old || old.line_id !== m.lineId || old.address_key !== m.key || old.body !== (m.body ?? "") || old.type !== m.type || old.date !== m.date;
		});
		c.executionCtx.waitUntil(showLines(c.env, (files ? rows : differs).flatMap((m) => [m.lineId, known.get(m.localId)?.line_id ?? m.lineId])));

		// New incoming messages: tell the other phones.
		const fresh = rows.filter((m) => m.type === 1 && !m.read && !m.spam && !known.has(m.localId) && t - m.date < NOTIFY_WINDOW_MS);
		const byLine = new Map<number, typeof fresh>();
		for (const m of fresh) byLine.set(m.lineId, [...(byLine.get(m.lineId) ?? []), m]);
		for (const [lineId, list] of byLine) {
			c.executionCtx.waitUntil(
				notifyIncoming(
					c.env,
					lineId,
					deviceId,
					list.map((m) => ({ localId: m.localId, address: m.address, sender: m.sender ?? null, body: m.body ?? "", date: m.date })),
				).catch((err) => console.error("notify failed", err)),
			);
		}
	}
	return c.json({ accepted: valid.length, rejected: messages.length - valid.length });
});

// ---------- Pictures and other files of MMS ----------

/** What the server doesn't have yet of this phone's messages: { wanted: [{ id, localId, n }] }, 50 at a time. */
deviceApi.get("/attachments", async (c) => c.json({ wanted: await wanted(c.env, c.var.deviceId) }));

/** The file itself, as the body. */
deviceApi.put("/attachments/:id", async (c) => {
	const line = await bring(c.env, c.var.deviceId, c.req.param("id"), await readFile(c));
	if (line !== null) c.executionCtx.waitUntil(showLines(c.env, [line]));
	return c.json({ ok: true });
});

/** The phone can't bring it (any more). */
deviceApi.delete("/attachments/:id", async (c) => {
	const line = await bring(c.env, c.var.deviceId, c.req.param("id"), null);
	if (line !== null) c.executionCtx.waitUntil(showLines(c.env, [line]));
	return c.json({ ok: true });
});

/** A picture of a message this phone is to send. */
deviceApi.get("/attachments/:id", async (c) => downloadToSend(c.env, c.var.deviceId, c.req.param("id")));

// ---------- Outbox ----------

export const OUTBOX_LEASE_MS = 10 * 60_000;
const OUTBOX_MAX_ATTEMPTS = 4;

/** Claims queued messages for this phone's lines (each is handed out once), with the SIM to send from. */
deviceApi.get("/outbox", async (c) => {
	const deviceId = c.var.deviceId;
	const t = now();
	const stale = t - OUTBOX_LEASE_MS;
	const mine = "line_id IN (SELECT id FROM messenger_lines WHERE device_id = ?1)";
	// Items claimed but never confirmed (the response was lost, or the app died before sending) are handed out again
	// after a while; the phone remembers which ids it already sent, so this never sends twice. After a few tries
	// they fail visibly instead of hanging in "sending".
	const [gaveUp, claimed] = await c.env.DB.batch([
		c.env.DB.prepare(
			`UPDATE messenger_outbox SET status = 'failed', error = 'The phone never confirmed sending this', updated_at = ?2
			 WHERE status = 'sending' AND updated_at < ?3 AND attempts >= ${OUTBOX_MAX_ATTEMPTS} AND ${mine} RETURNING line_id AS lineId`,
		).bind(deviceId, t, stale),
		c.env.DB.prepare(
			`UPDATE messenger_outbox SET status = 'sending', device_id = ?1, updated_at = ?2, attempts = attempts + 1
			 WHERE (status = 'pending' OR (status = 'sending' AND updated_at < ?3)) AND ${mine}
			 RETURNING id, address, body, line_id AS lineId, created_at AS createdAt`,
		).bind(deviceId, t, stale),
	]);
	const results = claimed.results as { id: string; address: string; body: string; lineId: number; createdAt: number }[];
	c.executionCtx.waitUntil(showLines(c.env, [...(gaveUp.results as { lineId: number }[]), ...results].map((r) => r.lineId)));
	const subs = new Map((await deviceLines(c.env, deviceId)).map((l) => [l.id, l.sub_id]));
	results.sort((a, b) => a.createdAt - b.createdAt);
	const pictures = await attachmentsOf(c.env, "outbox", results.map((r) => r.id));
	return c.json({
		items: results.map((r) => ({ ...r, subId: subs.get(r.lineId) ?? -1, attachments: pictures.get(r.id) ?? [] })),
	});
});

deviceApi.post("/outbox/:id", async (c) => {
	const body = await c.req.json<{ status?: string; error?: string }>().catch(() => null);
	if (body?.status !== "sent" && body?.status !== "failed") {
		return c.json({ error: "status must be 'sent' or 'failed'" }, 400);
	}
	const item = await c.env.DB.prepare("UPDATE messenger_outbox SET status = ?, error = ?, updated_at = ? WHERE id = ? AND device_id = ? RETURNING line_id")
		.bind(body.status, body.error?.slice(0, 500) ?? null, now(), c.req.param("id"), c.var.deviceId)
		.first<{ line_id: number }>();
	if (item && body.status === "sent") await forgetSent(c.env, c.req.param("id"));
	if (item) c.executionCtx.waitUntil(showLines(c.env, [item.line_id]));
	return c.json({ ok: true });
});

// ---------- Settings ----------

/** What the person changed on this phone: { settings: [{ name, value, at }] } (none is fine) → all of theirs, from every phone. */
deviceApi.put("/settings", async (c) => {
	const { settings } = await readJsonObject<{ settings?: unknown }>(c);
	const r = await saveSettings(c.env.DB, "messenger_settings", c.var.p.user.id, settings);
	if (r.changed) c.executionCtx.waitUntil(tellUser(c.env, c.var.p.user.id, c.var.deviceId));
	return c.json({ settings: r.settings });
});

/** A picture of theirs that a setting names, as the body. */
deviceApi.put("/backgrounds/:id", async (c) => {
	await saveBackground(c.env, c.var.p.user.id, c.req.param("id"), await readFile(c));
	return c.json({ ok: true });
});
deviceApi.get("/backgrounds/:id", async (c) =>
	c.body(new Uint8Array(await background(c.env, c.var.p.user.id, c.req.param("id"))), 200, {
		"content-type": "application/octet-stream",
		"x-content-type-options": "nosniff",
		"cache-control": "private, no-store",
	}),
);

// ---------- Crash reports ----------

/** Crash reports from the app; keeps the newest 100. */
deviceApi.post("/crash", async (c) => {
	const body = await c.req.json<{ report?: string }>().catch(() => null);
	if (!body?.report) return c.json({ error: "report is required" }, 400);
	await c.env.DB.batch([
		c.env.DB.prepare("INSERT INTO messenger_crashes (device_id, report, created_at) VALUES (?, ?, ?)").bind(
			c.var.deviceId,
			body.report.slice(0, 64_000),
			now(),
		),
		c.env.DB.prepare("DELETE FROM messenger_crashes WHERE id NOT IN (SELECT id FROM messenger_crashes ORDER BY id DESC LIMIT 100)"),
	]);
	return c.json({ ok: true });
});
