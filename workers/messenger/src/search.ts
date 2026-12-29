import type { Identity } from "@coco/auth-sdk";
import type { AgentSearchAdapter, ReadText } from "@coco/ai-sdk";
import { dateRange, decodeCursor, encodeCursor, normalize, type CocoItem, type CocoQuery, type DateRange } from "@coco/items";
import type { Context } from "hono";
import { can, readableClause, type Principal } from "./auth";
import { ApiError, convId, listLines } from "./core";
import type { AppEnv } from "./lib";

/**
 * Message search, the shared contract (docs/SHARED.md §3) over the synced messages: the `index` tier only (the phone's
 * own SMS store is its `device` tier; there is no provider to ask). Each message keeps its folded text in
 * `messages.search`, so every term is one `instr` (D1 refuses LIKE patterns over 50 bytes).
 */

/** The app name of messenger's items and pushes (docs/SHARED.md §1). */
export const ITEM_APP = "sms";

/** What a message is searched by: its text, its sender as written, and the sender's digits. */
export function searchText(body: string, address: string, key: string): string {
	return `${normalize(body)}\n${normalize(address)}\n${key}`;
}

const PHONE = /^\d+$/;

/** 1 when message `m` is unread for the caller (an incoming message newer than their read mark of its conversation). */
export const unreadExpr = (p: Principal) =>
	`(m.type = 1 AND m.date > COALESCE((SELECT cs.read_until FROM messenger_conv_state cs WHERE cs.user_id = ${Number(p.user.id)}
	   AND cs.line_id = m.line_id AND cs.address_key = m.address_key), ${Number(p.user.feedSince)}))`;

/**
 * The SQL condition (on `messages m`) for a parsed query: every term in the folded text; `from:` an incoming and `to:`
 * an outgoing message whose other party matches, `with:` either; `in:` lines whose name contains the value;
 * `is:unread` / `is:sent` / `is:received`; `after:` / `before:` as `range`. `lines` are the caller's readable lines
 * (for `in:`).
 */
export function queryCondition(p: Principal, q: CocoQuery, lines: { id: number; name: string }[], range: DateRange): { cond: string; binds: unknown[] } {
	let cond = "";
	const binds: unknown[] = [];
	for (const t of q.terms) {
		cond += " AND instr(m.search, ?) > 0";
		binds.push(t);
	}
	const party = (values: string[], direction: string) => {
		for (const v of values) {
			const digits = v.replace(/[\s+\-().]/g, "");
			// A whole number written nationally starts with a trunk 0 that the international form doesn't have.
			const number = digits.length >= 7 ? digits.replace(/^0+(?=\d)/, "") : digits;
			cond += `${direction} AND (instr(m.address_key, ?) > 0 OR instr(lower(m.address), ?) > 0)`;
			binds.push(PHONE.test(digits) ? number.slice(-10) : v, v);
		}
	};
	party(q.from, " AND m.type = 1");
	party(q.to, " AND m.type <> 1");
	party(q.with, "");
	if (q.sent) cond += " AND m.type <> 1";
	if (q.received) cond += " AND m.type = 1";
	if (range.from !== null) {
		cond += " AND m.date >= ?";
		binds.push(range.from);
	}
	if (range.to !== null) {
		cond += " AND m.date < ?";
		binds.push(range.to);
	}
	for (const name of q.in) {
		const ids = lines.filter((l) => normalize(l.name).includes(name)).map((l) => l.id);
		cond += ` AND m.line_id IN (${ids.join(",") || "NULL"})`;
	}
	if (q.unread) cond += ` AND ${unreadExpr(p)}`;
	return { cond, binds };
}

export type MessageRow = {
	device_id: string;
	local_id: number;
	line_id: number;
	address: string;
	address_key: string;
	/** Who wrote it, in a group. */
	sender: string | null;
	body: string;
	type: number;
	date: number;
};

/** A message as a shared item (docs/SHARED.md §1). */
export function messageItem(r: MessageRow, lineName: string, unread: boolean): CocoItem {
	return {
		app: ITEM_APP,
		id: `${r.device_id}:${r.local_id}`,
		container: String(r.line_id),
		containerName: lineName,
		thread: convId(r.line_id, r.address_key),
		date: r.date,
		title: r.address,
		who: r.address,
		snippet: r.body,
		unread,
		fromMe: r.type !== 1,
		data: {
			lineId: r.line_id,
			addressKey: r.address_key,
			address: r.address,
			...(r.sender !== null && { sender: r.sender }),
			body: r.body,
			deviceId: r.device_id,
			localId: r.local_id,
			type: r.type,
		},
	};
}

type Env = { Bindings: AppEnv; Variables: { identity: Identity; p: Principal } };

interface PageOptions {
	cursor: string | null;
	limit: number;
	container: string | null;
	tz: string;
}

/**
 * Every line the caller can read (spam and trash excluded), newest first; one page per query, all in one batch. Pages
 * never overlap and never reorder: each continues strictly after the previous one's last result (date, device, local id).
 */
async function searchPages(c: Context<Env>, queries: CocoQuery[], { cursor, limit, container, tz }: PageOptions) {
	const env = c.env;
	const p = c.var.p;
	const line = container === null ? null : /^\d+$/.test(container) ? Number(container) : NaN;
	if (line !== null && !can(p, line, "read")) throw new ApiError(404, "No such line");
	const lines = await listLines(env, p);
	const statements = queries.map((q) => {
		const binds: unknown[] = [];
		let cond = "m.deleted = 0 AND m.spam = 0 AND m.line_id IS NOT NULL" + readableClause(p, "m.line_id");
		if (line !== null) {
			cond += " AND m.line_id = ?";
			binds.push(line);
		}
		const query = queryCondition(p, q, lines, dateRange(q, tz));
		cond += query.cond;
		binds.push(...query.binds);
		if (cursor) {
			const [date, deviceId, localId] = decodeCursor(cursor, ["number", "string", "number"]);
			cond += " AND (m.date < ? OR (m.date = ? AND (m.device_id < ? OR (m.device_id = ? AND m.local_id < ?))))";
			binds.push(date, date, deviceId, deviceId, localId);
		}
		return env.DB.prepare(
			`SELECT m.device_id, m.local_id, m.line_id, m.address, m.address_key, m.sender, m.body, m.type, m.date, ${unreadExpr(p)} AS unread
			 FROM messenger_messages m WHERE ${cond}
			 ORDER BY m.date DESC, m.device_id DESC, m.local_id DESC LIMIT ?`,
		).bind(...binds, limit + 1);
	});
	const names = new Map(lines.map((l) => [l.id, l.name]));
	return (await env.DB.batch<MessageRow & { unread: number }>(statements)).map(({ results }) => {
		const page = results.slice(0, limit);
		const last = page.at(-1);
		return {
			items: page.map((r) => messageItem(r, names.get(r.line_id) ?? "Removed line", r.unread === 1)),
			next: results.length > limit && last ? encodeCursor([last.date, last.device_id, last.local_id]) : null,
		};
	});
}

export const searchAdapter: AgentSearchAdapter<Env> = {
	noun: "text message",
	read: readAround,
	index: async (q, { c, ...options }) => (await searchPages(c, [q], options))[0]!,
	indexAll: (queries, { c, ...options }) => searchPages(c, queries, { ...options, cursor: null }),
};

/** How many messages before and after a found one `read` shows. */
const AROUND = 10;

/** The conversation around a found message: what the agentic search's `read` tool shows beside it. */
async function readAround(item: CocoItem, { c, tz }: { c: Context<Env>; tz: string }): Promise<ReadText | null> {
	const p = c.var.p;
	const lineId = Number(item.data.lineId);
	const key = String(item.data.addressKey);
	if (!can(p, lineId, "read")) return null;
	// Messages of the same instant are ordered like search results: by device and local id.
	const side = (cmp: "<" | ">", order: "ASC" | "DESC") =>
		c.env.DB.prepare(
			`SELECT m.body, m.sender, m.type, m.date FROM messenger_messages m WHERE m.line_id = ? AND m.address_key = ? AND m.deleted = 0 AND m.spam = 0
			 AND (m.date, m.device_id, m.local_id) ${cmp} (?, ?, ?)
			 ORDER BY m.date ${order}, m.device_id ${order}, m.local_id ${order} LIMIT ?`,
		).bind(lineId, key, item.date, item.data.deviceId, item.data.localId, AROUND);
	const [older, newer] = (await c.env.DB.batch<{ body: string; sender: string | null; type: number; date: number }>([side("<", "DESC"), side(">", "ASC")])).map((r) => r.results);
	const when = new Intl.DateTimeFormat("en-CA", { timeZone: tz, dateStyle: "short", timeStyle: "short", hourCycle: "h23" });
	const line = (m: { body: string; sender: string | null; type: number; date: number }) => `${when.format(m.date)} ${m.type === 1 ? (m.sender ?? "them") : "me"}: ${m.body}`;
	return { before: older!.reverse().map(line), after: newer!.map(line) };
}
