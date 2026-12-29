import { attachmentsOf, picturesFor, type Attachment } from "./attachments";
import { can, OWNER_ID, permsFor, readableClause, type Perms, type Principal } from "./auth";
import { HttpError } from "@coco/worker-kit";
import { addressKey, groupOf, now, ONLINE_MS, type AppEnv, type Waiter } from "./lib";
import { group, itemPush, dateRange, parse, sidebar, syncPush, view as sidebarView, type SidebarView } from "@coco/items";
import { pushTo } from "./push";
import { ITEM_APP, messageItem, queryCondition } from "./search";
import { phonesThatCanRead, showLines, showUser, tellLine, tellUser } from "./tell";

/** An error the API answers as `{ error: message }` with `status` (see jsonErrorHandler in @coco/worker-kit). */
export class ApiError extends HttpError {
	constructor(status: 400 | 403 | 404 | 409 | 413 | 415 | 429, message: string) {
		super(status, message);
	}
}

// ---------- Lines ----------

export interface Line {
	id: number;
	name: string;
	number: string | null;
	carrier: string | null;
	slot: number | null;
	subId: number;
	deviceId: string;
	deviceName: string;
	online: boolean;
	lastSeenAt: number;
	perms: Perms;
}

type LineRow = {
	id: number;
	sub_id: number;
	slot: number | null;
	number: string | null;
	carrier: string | null;
	label: string | null;
	device_id: string;
	device_name: string;
	last_seen_at: number;
};

export function lineName(l: { label: string | null; number: string | null; slot: number | null }): string {
	return l.label || l.number || (l.slot !== null && l.slot >= 0 ? `SIM ${l.slot + 1}` : "SMS");
}

/**
 * Lines the caller can read, in a stable order (oldest phone first, then SIM slot). Removed lines (a SIM taken out, an
 * unpaired phone) are left out unless `includeRemoved`: their history stays readable, but nothing can be sent on them.
 */
export async function listLines(env: AppEnv, p: Principal, includeRemoved = false): Promise<Line[]> {
	const { results } = await env.DB.prepare(
		`SELECT l.id, l.sub_id, l.slot, l.number, l.carrier, l.label, l.device_id, l.removed_at,
		   COALESCE(d.name, 'Unpaired phone') AS device_name, COALESCE(d.last_seen_at, 0) AS last_seen_at
		 FROM messenger_lines l LEFT JOIN messenger_devices d ON d.id = l.device_id
		 WHERE (?1 = 1 OR l.removed_at IS NULL) ORDER BY d.created_at, l.slot, l.id`,
	)
		.bind(includeRemoved ? 1 : 0)
		.all<LineRow & { removed_at: number | null }>();
	const t = now();
	return results
		.map((r) => {
			const perms = permsFor(p, r.id);
			return {
				id: r.id,
				name: lineName(r),
				number: r.number,
				carrier: r.carrier,
				slot: r.slot,
				subId: r.sub_id,
				deviceId: r.device_id,
				deviceName: r.device_name,
				online: r.removed_at === null && t - r.last_seen_at < ONLINE_MS,
				lastSeenAt: r.last_seen_at,
				perms: r.removed_at === null ? perms : { ...perms, send: false },
			};
		})
		.filter((l) => l.perms.read);
}

async function lineOrThrow(env: AppEnv, p: Principal, lineId: number) {
	const line = (await listLines(env, p, true)).find((l) => l.id === lineId);
	if (!line) throw new ApiError(404, "No such line");
	return line;
}

// ---------- Views (the sidebar) ----------

/** One sidebar view of messenger (docs/SHARED.md §6) with its own fields. */
export interface View extends SidebarView {
	icon: string;
	/** Draft count etc. for views that show a plain total. */
	count?: number;
	enabled?: boolean;
	line?: { id: number; deviceName: string; number: string | null; online: boolean; lastSeenAt: number; canSend: boolean };
}

export const ARCHIVED = "(cs.archived_at IS NOT NULL AND cs.archived_at >= COALESCE(c.last_in, 0))";

/** The sidebar (docs/SHARED.md §6): each view has an `icon`; line views carry their line, Drafts its `count`. */
export async function views(env: AppEnv, p: Principal) {
	const lines = await listLines(env, p);
	const { results } = await env.DB.prepare(
		`SELECT c.line_id,
		   SUM(CASE WHEN ${ARCHIVED} THEN 0 ELSE 1 END) AS inbox,
		   SUM(CASE WHEN cs.starred = 1 THEN 1 ELSE 0 END) AS starred,
		   COUNT(*) AS total
		 FROM (SELECT m.line_id, m.address_key, MAX(m.date) AS last_in FROM messenger_messages m
		       WHERE m.type = 1 AND m.deleted = 0 AND m.spam = 0 AND m.line_id IS NOT NULL${readableClause(p, "m.line_id")}
		       GROUP BY m.line_id, m.address_key) c
		 LEFT JOIN messenger_conv_state cs ON cs.user_id = ? AND cs.line_id = c.line_id AND cs.address_key = c.address_key
		 WHERE c.last_in > COALESCE(cs.read_until, ?)
		 GROUP BY c.line_id`,
	)
		.bind(p.user.id, p.user.feedSince)
		.all<{ line_id: number; inbox: number; starred: number; total: number }>();
	const byLine = new Map(results.map((r) => [r.line_id, r]));
	const sum = (k: "inbox" | "starred" | "total") => results.reduce((n, r) => n + (r[k] ?? 0), 0);
	const drafts = await env.DB.prepare("SELECT COUNT(*) AS n FROM messenger_drafts WHERE user_id = ?").bind(p.user.id).first<{ n: number }>();
	const v = (id: string, name: string, icon: string, unread: number | null = null, extras: Omit<View, keyof SidebarView | "icon"> = {}): View =>
		sidebarView(id, name, unread, { icon, ...extras });

	return sidebar([
		group("mailbox", "", [
			v("inbox", "Inbox", "inbox", sum("inbox")),
			v("unread", "Unread", "unread", sum("total")),
			v("starred", "Starred", "star", sum("starred")),
			v("all", "All messages", "all"),
			v("archive", "Archive", "archive"),
		]),
		group(
			"lines",
			"Phone lines",
			lines.map((l) =>
				v(`line:${l.id}`, l.name, "sim", byLine.get(l.id)?.total ?? 0, {
					enabled: l.online,
					line: { id: l.id, deviceName: l.deviceName, number: l.number, online: l.online, lastSeenAt: l.lastSeenAt, canSend: l.perms.send },
				}),
			),
		),
		group("folders", "", [
			v("sent", "Sent", "sent"),
			v("drafts", "Drafts", "drafts", null, { count: drafts?.n ?? 0 }),
			v("spam", "Spam", "spam"),
			v("trash", "Trash", "trash"),
		]),
	]);
}

// ---------- Conversations ----------

export const VIEW_IDS = ["inbox", "unread", "starred", "all", "archive", "sent", "drafts", "spam", "trash"] as const;

export interface Conversation {
	id: string;
	lineId: number;
	line: string;
	address: string;
	addressKey: string;
	snippet: string;
	fromMe: boolean;
	/** What became of the message in `snippet`. A draft has none. */
	status?: Message["status"];
	lastDate: number;
	unread: number;
	starred: boolean;
	pinned: boolean;
	archived: boolean;
	draft: string | null;
}

type ConvRow = {
	line_id: number;
	address_key: string;
	address: string;
	body: string;
	date: number;
	type: number;
	last_in: number | null;
	starred: number | null;
	archived: number;
	pinned_at: number | null;
	unread: number;
};

export const convId = (lineId: number, key: string) => `${lineId}:${key}`;

function parseView(view: string): { kind: (typeof VIEW_IDS)[number] | "line"; lineId?: number } {
	const m = view.match(/^line:(\d+)$/);
	if (m) return { kind: "line", lineId: Number(m[1]) };
	if ((VIEW_IDS as readonly string[]).includes(view)) return { kind: view as (typeof VIEW_IDS)[number] };
	throw new ApiError(400, `Unknown view "${view}". See GET /api/v1/views.`);
}

/** The newest incoming message of conversation `c` that counts (not spam, not deleted), whatever the view or search. */
const LAST_IN = `(SELECT MAX(i.date) FROM messenger_messages i WHERE i.line_id = x.line_id AND i.address_key = x.address_key
	AND i.type = 1 AND i.deleted = 0 AND i.spam = 0)`;

export async function conversations(
	env: AppEnv,
	p: Principal,
	opts: { view?: string; before?: number; limit?: number; q?: string; tz?: string },
) {
	const view = parseView(opts.view || "inbox");
	const limit = Math.min(Math.max(opts.limit || 50, 1), 200);
	if (view.kind === "drafts") return draftList(env, p, opts.before, limit);
	if (view.kind === "trash") await emptyTrash(env);

	const msgFilter =
		view.kind === "spam"
			? "m.spam = 1 AND m.deleted = 0"
			: view.kind === "trash"
				? "m.deleted = 1"
				: view.kind === "sent"
					? "m.deleted = 0 AND m.spam = 0 AND m.type <> 1"
					: "m.deleted = 0 AND m.spam = 0";
	let lineCond = " AND m.line_id IS NOT NULL" + readableClause(p, "m.line_id");
	if (view.kind === "line") {
		if (!can(p, view.lineId!, "read")) throw new ApiError(404, "No such line");
		lineCond += ` AND m.line_id = ${Number(view.lineId)}`;
	}
	// The same query syntax and folding as search (docs/SHARED.md §2): conversations with a matching message.
	const lines = await listLines(env, p);
	const q = parse(opts.q ?? "");
	const { cond: qCond, binds: qBinds } = queryCondition(p, q, lines, dateRange(q, opts.tz ?? "UTC"));
	const convFilter =
		view.kind === "inbox"
			? `NOT ${ARCHIVED}`
			: view.kind === "archive"
				? ARCHIVED
				: view.kind === "starred"
					? "cs.starred = 1"
					: view.kind === "unread"
						? `c.last_in > COALESCE(cs.read_until, ${Number(p.user.feedSince)})` // an incoming message after the read mark
						: "1 = 1";
	const pinFirst = view.kind === "inbox" || view.kind === "line";
	const order = pinFirst ? "cs.pinned_at IS NULL, cs.pinned_at, c.date DESC" : "c.date DESC";

	// The newest matching message per conversation; archive state always uses the conversation's real last incoming
	// message (a search hit on an old message must not make a conversation look archived).
	const run = async (cond: string, binds: unknown[], lim: number) =>
		(
			await env.DB.prepare(
				`SELECT c.line_id, c.address_key, c.address, c.body, c.date, c.type, c.last_in,
				   cs.starred, cs.pinned_at, CASE WHEN ${ARCHIVED} THEN 1 ELSE 0 END AS archived,
				   (SELECT COUNT(*) FROM messenger_messages u WHERE u.line_id = c.line_id AND u.address_key = c.address_key
				      AND u.type = 1 AND u.deleted = 0 AND u.spam = 0 AND u.date > COALESCE(cs.read_until, ?)) AS unread
				 FROM (SELECT x.*, ${LAST_IN} AS last_in
				       FROM (SELECT m.line_id, m.address_key, m.address, m.body, m.date, m.type,
				               ROW_NUMBER() OVER (PARTITION BY m.line_id, m.address_key ORDER BY m.date DESC, m.local_id DESC) AS rn
				             FROM messenger_messages m WHERE ${msgFilter}${lineCond}${qCond}) x
				       WHERE x.rn = 1) c
				 LEFT JOIN messenger_conv_state cs ON cs.user_id = ? AND cs.line_id = c.line_id AND cs.address_key = c.address_key
				 WHERE ${convFilter} AND ${cond}
				 ORDER BY ${order} LIMIT ?`,
			)
				.bind(p.user.feedSince, ...qBinds, p.user.id, ...binds, lim)
				.all<ConvRow>()
		).results;

	// Pinned conversations all come first, on the first page; the limit and `before` apply to the others.
	const unpinned = pinFirst ? "cs.pinned_at IS NULL" : "1 = 1";
	const pinned = pinFirst && opts.before === undefined ? await run("cs.pinned_at IS NOT NULL", [], -1) : [];
	let rows = opts.before === undefined ? await run(unpinned, [], limit + 1) : await run(`${unpinned} AND c.date < ?`, [opts.before], limit + 1);
	let hasMore = rows.length > limit;
	if (hasMore) {
		const edge = rows[limit - 1].date;
		if (rows[limit].date === edge) {
			// `before` is exclusive, so conversations with the same date must never be split across pages.
			const [ties, older] = await Promise.all([run(`${unpinned} AND c.date = ?`, [edge], -1), run(`${unpinned} AND c.date < ?`, [edge], 1)]);
			rows = [...rows.filter((r) => r.date > edge), ...ties];
			hasMore = older.length > 0;
		} else rows = rows.slice(0, limit);
	}

	const names = new Map(lines.map((l) => [l.id, l.name]));
	const drafts = await draftMap(env, p);
	const items: Conversation[] = [...pinned, ...rows].map((r) => ({
		id: convId(r.line_id, r.address_key),
		lineId: r.line_id,
		line: names.get(r.line_id) ?? "Removed line",
		address: r.address,
		addressKey: r.address_key,
		snippet: r.body,
		fromMe: r.type !== 1,
		status: statusOf(r.type),
		lastDate: r.date,
		unread: r.unread,
		starred: r.starred === 1,
		pinned: r.pinned_at !== null,
		archived: r.archived === 1,
		draft: drafts.get(convId(r.line_id, r.address_key)) ?? null,
	}));
	const next = hasMore ? rows[rows.length - 1].date : null;
	return { view: opts.view || "inbox", items, hasMore, next };
}

// ---------- One conversation ----------

export interface Message {
	id: string;
	date: number;
	body: string;
	/** Who wrote it, in a group. */
	sender?: string;
	type: number;
	fromMe: boolean;
	status: "received" | "sent" | "sending" | "failed";
	spam: boolean;
	trashed: boolean;
	/** An MMS's pictures and other files. `body` names them on its first line, for where only text fits. */
	attachments?: Attachment[];
}

const statusOf = (type: number): Message["status"] =>
	type === 1 ? "received" : type === 2 ? "sent" : type === 5 ? "failed" : "sending";

export async function conversationState(env: AppEnv, p: Principal, lineId: number, key: string) {
	const row = await env.DB.prepare(
		"SELECT read_until, starred, archived_at, pinned_at FROM messenger_conv_state WHERE user_id = ? AND line_id = ? AND address_key = ?",
	)
		.bind(p.user.id, lineId, key)
		.first<{ read_until: number; starred: number; archived_at: number | null; pinned_at: number | null }>();
	return row ?? { read_until: p.user.feedSince, starred: 0, archived_at: null, pinned_at: null };
}

export async function thread(
	env: AppEnv,
	p: Principal,
	lineId: number,
	key: string,
	opts: { trash?: boolean; before?: number; limit?: number } = {},
) {
	const line = await lineOrThrow(env, p, lineId);
	const limit = Math.min(Math.max(opts.limit || 100, 1), 500);
	type Row = { device_id: string; local_id: number; date: number; body: string; type: number; spam: number; deleted: number; address: string; sender: string | null };
	const page = (cond: string, bind: number, lim: number) =>
		env.DB.prepare(
			`SELECT device_id, local_id, date, body, type, spam, deleted, address, sender FROM messenger_messages
			 WHERE line_id = ? AND address_key = ? AND deleted = ? AND ${cond} ORDER BY date DESC, local_id DESC LIMIT ?`,
		)
			.bind(lineId, key, opts.trash ? 1 : 0, bind, lim)
			.all<Row>()
			.then((r) => r.results);
	const [first, state, last, pending, draft] = await Promise.all([
		page("date < ?", opts.before ?? Number.MAX_SAFE_INTEGER, limit + 1),
		conversationState(env, p, lineId, key),
		env.DB.prepare(
			`SELECT (SELECT address FROM messenger_messages WHERE line_id = ?1 AND address_key = ?2 ORDER BY date DESC LIMIT 1) AS address,
			   (SELECT MAX(date) FROM messenger_messages WHERE line_id = ?1 AND address_key = ?2 AND type = 1 AND deleted = 0 AND spam = 0) AS last_in,
			   (SELECT COUNT(*) FROM messenger_messages WHERE line_id = ?1 AND address_key = ?2 AND type = 1 AND deleted = 0 AND spam = 0
			      AND date > COALESCE((SELECT read_until FROM messenger_conv_state WHERE user_id = ?3 AND line_id = ?1 AND address_key = ?2), ?4)) AS unread`,
		)
			.bind(lineId, key, p.user.id, p.user.feedSince)
			.first<{ address: string | null; last_in: number | null; unread: number }>(),
		env.DB.prepare(
			`SELECT id, body, status, error, created_at, address FROM messenger_outbox
			 WHERE line_id = ? AND address_key = ? AND status <> 'sent' ORDER BY created_at`,
		)
			.bind(lineId, key)
			.all<{ id: string; body: string; status: string; error: string | null; created_at: number; address: string }>(),
		env.DB.prepare("SELECT body FROM messenger_drafts WHERE user_id = ? AND line_id IN (0, ?) AND address_key = ? ORDER BY line_id DESC")
			.bind(p.user.id, lineId, key)
			.first<{ body: string }>(),
	]);
	let results = first;
	let hasMore = results.length > limit;
	if (hasMore) {
		const edge = results[limit - 1].date;
		if (results[limit].date === edge) {
			// Paging uses `before=<date of the first message>` (exclusive): never split messages with the same date.
			const [ties, older] = await Promise.all([page("date = ?", edge, -1), page("date < ?", edge, 1)]);
			results = [...results.filter((r) => r.date > edge), ...ties];
			hasMore = older.length > 0;
		} else results = results.slice(0, limit);
	}
	const [files, sending] = await Promise.all([
		attachmentsOf(env, "message", results.filter((m) => m.local_id < 0).map((m) => `${m.device_id}:${m.local_id}`)), // MMS have negative ids
		attachmentsOf(env, "outbox", pending.results.map((o) => o.id)),
	]);
	const messages: Message[] = results
		.slice()
		.reverse()
		.map((m) => ({
			id: `${m.device_id}:${m.local_id}`,
			date: m.date,
			body: m.body,
			...(m.sender !== null && { sender: m.sender }),
			type: m.type,
			fromMe: m.type !== 1,
			status: statusOf(m.type),
			spam: m.spam === 1,
			trashed: m.deleted === 1,
			attachments: files.get(`${m.device_id}:${m.local_id}`),
		}));
	// The whole conversation's unread count (as in the lists), not just this page's.
	const unread = last?.unread ?? 0;
	const address = results[0]?.address ?? last?.address ?? pending.results[0]?.address ?? key;
	return {
		conversation: {
			id: convId(lineId, key),
			lineId,
			line: line.name,
			lineOnline: line.online,
			canSend: line.perms.send,
			canOrganize: line.perms.organize,
			address,
			addressKey: key,
			unread,
			readUntil: state.read_until,
			starred: state.starred === 1,
			pinned: state.pinned_at !== null,
			archived: state.archived_at !== null && state.archived_at >= (last?.last_in ?? 0),
			draft: draft?.body ?? null,
		},
		messages,
		pending: pending.results.map((o) => ({
			id: o.id,
			body: o.body,
			status: o.status,
			error: o.error,
			createdAt: o.created_at,
			attachments: sending.get(o.id),
		})),
		hasMore,
	};
}

// ---------- Per-user state ----------

export interface StateChange {
	read?: boolean;
	starred?: boolean;
	archived?: boolean;
	pinned?: boolean;
	/** With read: true, read only up to this time (ms): e.g. the notification that was marked read, not anything newer. */
	until?: number;
}

/** Read/star/archive/pin are the caller's own (shared by all of the caller's clients, nobody else's). */
export async function setState(env: AppEnv, ctx: Waiter, p: Principal, lineId: number, key: string, change: StateChange) {
	if (!can(p, lineId, "read")) throw new ApiError(404, "No such line");
	const latest = await env.DB.prepare(
		`SELECT MAX(date) AS last, MAX(CASE WHEN type = 1 AND deleted = 0 AND spam = 0 THEN date END) AS last_in
		 FROM messenger_messages WHERE line_id = ? AND address_key = ?`,
	)
		.bind(lineId, key)
		.first<{ last: number | null; last_in: number | null }>();
	const feedSince = p.user.feedSince;
	// Marks are tied to the messages the server has, not to the clock: a message the phone received a moment ago but
	// hasn't uploaded yet hasn't been seen, so it must still come in unread (and bring an archived conversation back).
	const readMark =
		change.read === true && change.until !== undefined
			? Math.max(feedSince, Math.min(change.until, now()))
			: change.read === true
				? Math.max(feedSince, latest?.last ?? feedSince) : change.read === false ? (latest?.last_in ?? 1) - 1 : null;
	const archivedAt = change.archived ? (latest?.last_in ?? 0) : null;
	const t = now();
	// Only the fields in `change` are written, atomically, so two clients changing different things at once don't undo
	// each other. Read marks only move in the requested direction.
	await env.DB.prepare(
		`INSERT INTO messenger_conv_state (user_id, line_id, address_key, read_until, starred, archived_at, pinned_at, updated_at)
		 VALUES (?1, ?2, ?3, CASE ?4 WHEN 0 THEN MIN(?5, ?6) ELSE COALESCE(?5, ?6) END, COALESCE(?7, 0), ?8, CASE ?9 WHEN 1 THEN ?10 END, ?10)
		 ON CONFLICT (user_id, line_id, address_key) DO UPDATE SET
		   read_until = CASE ?4 WHEN 1 THEN MAX(read_until, ?5) WHEN 0 THEN MIN(read_until, ?5) ELSE read_until END,
		   starred = COALESCE(?7, starred),
		   archived_at = CASE ?11 WHEN 1 THEN ?8 ELSE archived_at END,
		   pinned_at = CASE ?9 WHEN 1 THEN COALESCE(pinned_at, ?10) WHEN 0 THEN NULL ELSE pinned_at END,
		   updated_at = ?10`,
	)
		.bind(
			p.user.id,
			lineId,
			key,
			change.read === undefined ? null : change.read ? 1 : 0,
			readMark,
			feedSince,
			change.starred === undefined ? null : change.starred ? 1 : 0,
			archivedAt,
			change.pinned === undefined ? null : change.pinned ? 1 : 0,
			t,
			change.archived === undefined ? 0 : 1,
		)
		.run();
	ctx.waitUntil(tellUser(env, p.user.id, p.client.kind === "device" ? p.client.id : null));
	const s = await conversationState(env, p, lineId, key);
	return {
		readUntil: s.read_until,
		starred: s.starred === 1,
		archived: s.archived_at !== null && s.archived_at >= (latest?.last_in ?? 0),
		pinned: s.pinned_at !== null,
	};
}

/**
 * Moves a user's read mark forward only (a phone reporting messages it has shown as read, or the user replying).
 * Returns whether the mark moved.
 */
export async function markReadUpTo(env: AppEnv, userId: number, feedSince: number, lineId: number, key: string, until: number) {
	const t = now();
	const r = await env.DB.prepare(
		`INSERT INTO messenger_conv_state (user_id, line_id, address_key, read_until, updated_at) VALUES (?, ?, ?, ?, ?)
		 ON CONFLICT (user_id, line_id, address_key) DO UPDATE SET read_until = excluded.read_until, updated_at = excluded.updated_at
		 WHERE excluded.read_until > messenger_conv_state.read_until`,
	)
		.bind(userId, lineId, key, Math.max(until, feedSince), t)
		.run();
	return r.meta.changes > 0;
}

// ---------- Shared state: spam and trash ----------

/** How long what was deleted stays in the trash. The phone does the same with its own (android/apps/messenger, sms/Trash.kt). */
export const TRASH_DAYS = 30;

/** Deletes for good what has been in the trash that long, with its files. Runs when the trash is opened and when a phone uploads. */
export async function emptyTrash(env: AppEnv) {
	const due = "deleted = 1 AND updated_at < ?";
	const before = now() - TRASH_DAYS * 24 * 3600_000;
	if (!(await env.DB.prepare(`SELECT 1 FROM messenger_messages WHERE ${due} LIMIT 1`).bind(before).first())) return;
	const files = `SELECT a.id FROM messenger_attachments a JOIN messenger_messages m ON m.device_id = a.device_id AND m.local_id = a.local_id WHERE m.deleted = 1 AND m.updated_at < ?`;
	await env.DB.batch([
		env.DB.prepare(`DELETE FROM messenger_attachment_data WHERE id IN (${files})`).bind(before),
		env.DB.prepare(`DELETE FROM messenger_attachments WHERE id IN (${files})`).bind(before),
		env.DB.prepare(`DELETE FROM messenger_messages WHERE ${due}`).bind(before),
	]);
}

export async function setConversationFlag(
	env: AppEnv,
	ctx: Waiter,
	p: Principal,
	lineId: number,
	key: string,
	flag: "spam" | "trashed",
	value: boolean,
	/** Only messages up to this time (ms): a phone that was offline mustn't move what came in since. */
	until = Number.MAX_SAFE_INTEGER,
) {
	if (!can(p, lineId, "read")) throw new ApiError(404, "No such line");
	if (!can(p, lineId, "organize")) throw new ApiError(403, "Needs the organize permission on this line");
	const sql =
		flag === "spam"
			? "UPDATE messenger_messages SET spam = ?, updated_at = ? WHERE line_id = ? AND address_key = ? AND date <= ? AND deleted = 0"
			: "UPDATE messenger_messages SET deleted = ?, updated_at = ? WHERE line_id = ? AND address_key = ? AND date <= ?";
	const r = await env.DB.prepare(sql).bind(value ? 1 : 0, now(), lineId, key, until).run();
	ctx.waitUntil(tellLine(env, lineId, p.client.kind === "device" ? p.client.id : null));
	return { changed: r.meta.changes };
}

export async function messageAction(
	env: AppEnv,
	ctx: Waiter,
	p: Principal,
	ids: string[],
	action: "spam" | "unspam" | "trash" | "restore",
) {
	const keys = ids
		.map((id) => id.match(/^([^:]+):(-?\d+)$/))
		.filter((m): m is RegExpMatchArray => !!m)
		.map((m) => ({ device: m[1], local: Number(m[2]) }));
	if (keys.length === 0 || keys.length > 500) throw new ApiError(400, "Expected 1–500 message ids");
	const { results: found } = await env.DB.prepare(
		`SELECT device_id, local_id, line_id FROM messenger_messages
		 WHERE (device_id || ':' || local_id) IN (SELECT value FROM json_each(?))`,
	)
		.bind(JSON.stringify(keys.map((k) => `${k.device}:${k.local}`)))
		.all<{ device_id: string; local_id: number; line_id: number }>();
	// Messages on lines the caller can't read are treated exactly like ids that don't exist (no existence leak).
	const results = found.filter((r) => can(p, r.line_id, "read"));
	for (const r of results) {
		if (!can(p, r.line_id, "organize")) throw new ApiError(403, "Needs the organize permission on this line");
	}
	const [col, val] = { spam: ["spam", 1], unspam: ["spam", 0], trash: ["deleted", 1], restore: ["deleted", 0] }[action] as [string, number];
	const t = now();
	const stmt = env.DB.prepare(`UPDATE messenger_messages SET ${col} = ?, updated_at = ? WHERE device_id = ? AND local_id = ?`);
	if (results.length) await env.DB.batch(results.map((r) => stmt.bind(val, t, r.device_id, r.local_id)));
	for (const lineId of new Set(results.map((r) => r.line_id))) {
		ctx.waitUntil(tellLine(env, lineId, p.client.kind === "device" ? p.client.id : null));
	}
	return { changed: results.length };
}

// ---------- Sending ----------

export async function send(
	env: AppEnv,
	ctx: Waiter,
	p: Principal,
	input: { line?: number; to?: string; body?: string; clientId?: string; attachments?: unknown },
) {
	const clientId = typeof input.clientId === "string" && input.clientId ? input.clientId.slice(0, 100) : null;
	if (clientId) {
		const prev = await sentBefore(env, p, clientId);
		if (prev) return prev;
	}
	// A group's address, however it was written, is its people with commas between.
	const people = groupOf(input.to ?? "");
	const to = people ? people.join(", ") : input.to?.trim();
	const body = input.body?.trim() ?? "";
	const id = crypto.randomUUID();
	const pictures = await picturesFor(env, p, input.attachments, id);
	if (!to || !(body || pictures.length)) throw new ApiError(400, "Expected { line, to, body } or { line, to, attachments }");
	if (body.length > 5000) throw new ApiError(413, "Message too long");
	const key = addressKey(to);
	const lines = (await listLines(env, p)).filter((l) => l.perms.send);
	let lineId = input.line;
	if (lineId === undefined) {
		if (lines.length === 1) lineId = lines[0].id;
		else {
			// Reply on the line the conversation is already on, if exactly one sendable line has it.
			const { results } = await env.DB.prepare(
				"SELECT DISTINCT line_id FROM messenger_messages WHERE address_key = ? AND line_id IS NOT NULL",
			)
				.bind(key)
				.all<{ line_id: number }>();
			const candidates = results.map((r) => r.line_id).filter((id) => lines.some((l) => l.id === id));
			if (candidates.length !== 1) throw new ApiError(400, "Say which line to send from: { line: <id> } (see GET /api/v1/lines)");
			lineId = candidates[0];
		}
	}
	const line = lines.find((l) => l.id === lineId);
	if (!line) {
		if (can(p, Number(lineId), "read")) throw new ApiError(403, "Needs the send permission on this line");
		throw new ApiError(404, "No such line");
	}
	const t = now();
	try {
		await env.DB.batch([
			env.DB.prepare(
				`INSERT INTO messenger_outbox (id, address, address_key, body, status, line_id, user_id, client_id, created_at, updated_at)
				 VALUES (?, ?, ?, ?, 'pending', ?, ?, ?, ?, ?)`,
			).bind(id, to, key, body, line.id, p.user.id, clientId, t, t),
			...pictures,
			env.DB.prepare("DELETE FROM messenger_drafts WHERE user_id = ? AND line_id IN (0, ?) AND address_key = ?").bind(p.user.id, line.id, key),
		]);
	} catch (e) {
		// The same clientId raced in from a retry: answer with the one that won.
		const prev = clientId ? await sentBefore(env, p, clientId) : null;
		if (prev) return prev;
		throw e;
	}
	// Replying means you've seen the conversation, up to its newest message the server has (not "now": a message
	// received a moment ago but not uploaded yet stays unread).
	const last = await env.DB.prepare("SELECT MAX(date) AS last FROM messenger_messages WHERE line_id = ? AND address_key = ?")
		.bind(line.id, key)
		.first<{ last: number | null }>();
	if (last?.last && (await markReadUpTo(env, p.user.id, p.user.feedSince, line.id, key, last.last))) {
		ctx.waitUntil(tellUser(env, p.user.id, p.client.kind === "device" ? p.client.id : null));
	}
	ctx.waitUntil(showLines(env, [line.id]));
	// The sending phone claims its outbox on any sync push.
	ctx.waitUntil(pushTo(env, [line.deviceId], syncPush(ITEM_APP)));
	return { id, status: "pending", lineId: line.id, conversation: convId(line.id, key), lineOnline: line.online };
}

async function sentBefore(env: AppEnv, p: Principal, clientId: string) {
	const row = await env.DB.prepare(
		"SELECT id, status, line_id, address_key FROM messenger_outbox WHERE user_id = ? AND client_id = ?",
	)
		.bind(p.user.id, clientId)
		.first<{ id: string; status: string; line_id: number; address_key: string }>();
	if (!row) return null;
	const line = (await listLines(env, p)).find((l) => l.id === row.line_id);
	return { id: row.id, status: row.status, lineId: row.line_id, conversation: convId(row.line_id, row.address_key), lineOnline: line?.online ?? false, duplicate: true };
}

export async function outboxStatus(env: AppEnv, p: Principal, id: string) {
	const row = await env.DB.prepare("SELECT id, line_id, user_id, address, body, status, error, created_at, updated_at FROM messenger_outbox WHERE id = ?")
		.bind(id)
		.first<{ id: string; line_id: number; user_id: number; address: string; body: string; status: string; error: string | null; created_at: number; updated_at: number }>();
	if (!row || (row.user_id !== p.user.id && !can(p, row.line_id, "read"))) throw new ApiError(404, "Not found");
	return {
		id: row.id,
		lineId: row.line_id,
		to: row.address,
		body: row.body,
		status: row.status,
		error: row.error,
		createdAt: row.created_at,
		updatedAt: row.updated_at,
	};
}

// ---------- Drafts (per user) ----------

async function draftMap(env: AppEnv, p: Principal) {
	const { results } = await env.DB.prepare("SELECT line_id, address_key, body FROM messenger_drafts WHERE user_id = ?")
		.bind(p.user.id)
		.all<{ line_id: number; address_key: string; body: string }>();
	return new Map(results.map((d) => [convId(d.line_id, d.address_key), d.body]));
}

async function draftList(env: AppEnv, p: Principal, before: number | undefined, limit: number) {
	const { results } = await env.DB.prepare(
		"SELECT id, line_id, address, address_key, body, updated_at FROM messenger_drafts WHERE user_id = ? AND updated_at < ? ORDER BY updated_at DESC LIMIT ?",
	)
		.bind(p.user.id, before ?? Number.MAX_SAFE_INTEGER, limit + 1)
		.all<{ id: string; line_id: number; address: string; address_key: string; body: string; updated_at: number }>();
	const names = new Map((await listLines(env, p)).map((l) => [l.id, l.name]));
	const hasMore = results.length > limit;
	const items = results.slice(0, limit).map((d) => ({
		id: convId(d.line_id, d.address_key),
		draftId: d.id,
		lineId: d.line_id,
		line: names.get(d.line_id) ?? "",
		address: d.address,
		addressKey: d.address_key,
		snippet: d.body,
		fromMe: true,
		lastDate: d.updated_at,
		unread: 0,
		starred: false,
		pinned: false,
		archived: false,
		draft: d.body,
	}));
	return { view: "drafts", items, hasMore, next: hasMore ? (items.at(-1)?.lastDate ?? null) : null };
}

export async function saveDraft(env: AppEnv, ctx: Waiter, p: Principal, input: { line?: number; to?: string; body?: string }) {
	const to = input.to?.trim();
	if (!to) throw new ApiError(400, "Expected { line?, to, body }");
	const lineId = input.line ?? 0;
	if (lineId !== 0 && !can(p, lineId, "read")) throw new ApiError(404, "No such line");
	const key = addressKey(to);
	if (!input.body?.trim()) {
		// Clearing a conversation's draft also clears the one started before a line was picked.
		await env.DB.prepare("DELETE FROM messenger_drafts WHERE user_id = ? AND line_id IN (0, ?) AND address_key = ?").bind(p.user.id, lineId, key).run();
		ctx.waitUntil(showUser(env, p.user.id));
		return { deleted: true };
	}
	const row = await env.DB.prepare(
		`INSERT INTO messenger_drafts (id, user_id, line_id, address, address_key, body, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)
		 ON CONFLICT (user_id, line_id, address_key) DO UPDATE SET address = excluded.address, body = excluded.body, updated_at = excluded.updated_at
		 RETURNING id`,
	)
		.bind(crypto.randomUUID(), p.user.id, lineId, to, key, input.body.slice(0, 5000), now())
		.first<{ id: string }>();
	ctx.waitUntil(showUser(env, p.user.id));
	return { id: row!.id, conversation: convId(lineId, key) };
}

export async function deleteDraft(env: AppEnv, ctx: Waiter, p: Principal, id: string) {
	await env.DB.prepare("DELETE FROM messenger_drafts WHERE id = ? AND user_id = ?").bind(id, p.user.id).run();
	ctx.waitUntil(showUser(env, p.user.id));
}

// ---------- Changes feed ----------

/**
 * The cursor trails the clock by this much. A write takes its timestamp before it commits (and Workers on other
 * machines have slightly different clocks), so a poll can run before a write stamped earlier than the poll has
 * landed. Re-sending the last few seconds is harmless: states and flags are snapshots, not deltas.
 */
export const CHANGES_LAG_MS = 5_000;

type StateRow = { line_id: number; address_key: string; read_until: number; starred: number; archived_at: number | null; pinned_at: number | null; updated_at: number };
type FlagRow = { device_id: string; local_id: number; line_id: number; address_key: string; spam: number; deleted: number; updated_at: number };

/**
 * What changed since `since` (ms): the caller's own conversation state, and spam/trash flags of messages on readable
 * lines, set *or cleared* (messages.updated_at only moves when a message's flags change). An initial sync (`since=0`)
 * only needs what is flagged now.
 */
export async function changes(env: AppEnv, p: Principal, since: number) {
	const t = now();
	const max = 1000;
	const horizon = t - CHANGES_LAG_MS;
	const stateQuery = (cond: string, binds: number[], lim: number) =>
		env.DB.prepare(
			`SELECT line_id, address_key, read_until, starred, archived_at, pinned_at, updated_at FROM messenger_conv_state
			 WHERE user_id = ? AND ${cond}${readableClause(p, "line_id")} ORDER BY updated_at LIMIT ?`,
		)
			.bind(p.user.id, ...binds, lim)
			.all<StateRow>()
			.then((r) => r.results);
	const flagQuery = (cond: string, binds: number[], lim: number) =>
		env.DB.prepare(
			`SELECT device_id, local_id, line_id, address_key, spam, deleted, updated_at FROM messenger_messages
			 WHERE ${cond}${since > 0 ? "" : " AND (spam = 1 OR deleted = 1)"} AND line_id IS NOT NULL${readableClause(p, "line_id")}
			 ORDER BY updated_at LIMIT ?`,
		)
			.bind(...binds, lim)
			.all<FlagRow>()
			.then((r) => r.results);
	/** One list, up to `max` rows; returns the rows and the cursor up to which they are complete. */
	async function page<R extends { updated_at: number }>(query: (cond: string, binds: number[], lim: number) => Promise<R[]>) {
		const rows = await query("updated_at > ?", [since], max);
		if (rows.length < max) return { rows, upTo: horizon };
		const edge = rows[rows.length - 1].updated_at;
		// A single write can stamp thousands of rows with the same time (trashing a long conversation): never split a
		// timestamp across pages, or the next poll (`> cursor`) would skip the rest or never get past it.
		if (edge <= horizon) return { rows: [...rows.filter((r) => r.updated_at < edge), ...(await query("updated_at = ?", [edge], -1))], upTo: edge };
		// Truncated inside the lag window: return everything recent, the cursor can't pass the horizon anyway.
		return { rows: await query("updated_at > ?", [since], -1), upTo: horizon };
	}
	const [states, flagged] = await Promise.all([page(stateQuery), page(flagQuery)]);
	return {
		cursor: Math.max(0, Math.min(states.upTo, flagged.upTo)),
		states: states.rows.map((s) => ({
			conversation: convId(s.line_id, s.address_key),
			lineId: s.line_id,
			addressKey: s.address_key,
			readUntil: s.read_until,
			starred: s.starred === 1,
			archivedAt: s.archived_at,
			pinned: s.pinned_at !== null,
			updatedAt: s.updated_at,
		})),
		messages: flagged.rows.map((m) => ({
			id: `${m.device_id}:${m.local_id}`,
			deviceId: m.device_id,
			localId: m.local_id,
			lineId: m.line_id,
			addressKey: m.address_key,
			spam: m.spam === 1,
			trashed: m.deleted === 1,
			updatedAt: m.updated_at,
		})),
	};
}

// ---------- Telling phones ----------

/** New incoming SMS on one phone: notify every other phone whose user can read that line (one kind=item push each). */
export async function notifyIncoming(
	env: AppEnv,
	lineId: number,
	fromDevice: string,
	messages: { localId: number; address: string; sender: string | null; body: string; date: number }[],
) {
	if (!messages.length) return;
	const phones = await phonesThatCanRead(env, lineId, fromDevice);
	if (!phones.length) return;
	const line = await env.DB.prepare("SELECT label, number, slot FROM messenger_lines WHERE id = ?")
		.bind(lineId)
		.first<{ label: string | null; number: string | null; slot: number | null }>();
	for (const m of messages.slice(-5)) {
		const item = messageItem(
			{ device_id: fromDevice, local_id: m.localId, line_id: lineId, address: m.address, address_key: addressKey(m.address), sender: m.sender, body: m.body, type: 1, date: m.date },
			line ? lineName(line) : "",
			true,
		);
		// The body travels once, as the snippet: data carries ids only (docs/SHARED.md §5).
		const { body: _body, ...data } = item.data;
		await pushTo(env, phones, itemPush({ ...item, data }, { preview: true }));
	}
}

export { OWNER_ID };
