/**
 * The phone's own push connection: one Durable Object per device holds the phone's WebSocket and the messages the phone
 * hasn't confirmed yet. It hibernates between messages (an idle connection costs nothing) and stores in SQLite, so it
 * runs on Cloudflare's free plan.
 *
 * On the wire (docs/messenger/API.md §5): server → phone `{"id":"…","data":{…}}`, phone → server `{"ack":"…"}` once
 * handled, "ping" → "pong". What isn't acked is sent again, in order, on the next connect.
 *
 * The worker that owns the devices decides who may connect and who gets what; this object only keeps and delivers.
 * Sockets and waiting messages belong to one Coco Auth session: a phone gets what was sent to the session it connects
 * with, and ending an old session leaves the phone's new one alone.
 */
import { DurableObject } from "cloudflare:workers";

/** Unconfirmed messages kept for a phone that is away: the newest this many… */
export const MAX_QUEUED = 200;
/** …and none older than this. */
export const MAX_QUEUED_MS = 3 * 86_400_000;

/** The same phone opened a newer socket. */
export const CLOSE_REPLACED = 4000;
/** This phone is signed out, removed, disabled or no longer uses the socket: it stays away until it registers again. */
export const CLOSE_ENDED = 4001;

/** The header the worker names the connecting session in (set by {@link connectSocket}, never by the phone). */
const SESSION_HEADER = "x-coco-session";
/** An ack is `{"ack":"<uuid>"}`: anything much longer isn't one. */
const MAX_ACK_CHARS = 200;

type Queued = { id: string; data: string };

export class PushHub extends DurableObject {
	#created = false;

	constructor(ctx: DurableObjectState, env: Cloudflare.Env) {
		super(ctx, env);
		// Answered by the runtime itself, so a phone's keep-alive never wakes this object.
		ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
	}

	/** The SQL storage with the queue in it (made on first use: `end` empties the storage). */
	get #sql(): SqlStorage {
		const { sql } = this.ctx.storage;
		if (this.#created) return sql;
		sql.exec(
			`CREATE TABLE IF NOT EXISTS queue (
				seq INTEGER PRIMARY KEY AUTOINCREMENT,
				id TEXT NOT NULL UNIQUE,
				session TEXT NOT NULL,
				kind TEXT NOT NULL,
				data TEXT NOT NULL,       -- the message's data, as JSON
				created_at INTEGER NOT NULL
			)`,
		);
		this.#created = true;
		return sql;
	}

	/** The phone connects: its older sockets close, then everything it hasn't confirmed is sent, oldest first. */
	override async fetch(request: Request): Promise<Response> {
		const session = request.headers.get(SESSION_HEADER);
		if (!session || request.headers.get("upgrade")?.toLowerCase() !== "websocket") {
			return new Response("Expected a WebSocket", { status: 426 });
		}
		for (const old of this.ctx.getWebSockets()) close(old, CLOSE_REPLACED, "replaced");
		const { 0: phone, 1: server } = new WebSocketPair();
		this.ctx.acceptWebSocket(server, [session]);
		this.#prune(Date.now());
		for (const m of this.#sql.exec<Queued>("SELECT id, data FROM queue WHERE session = ? ORDER BY seq", session)) server.send(frame(m));
		return new Response(null, { status: 101, webSocket: phone });
	}

	/**
	 * Keeps a message until the phone confirms it, and sends it at once if `session`'s socket is open. True when it was
	 * written to an open socket; false when it waits for the phone to connect.
	 */
	async deliver(session: string, data: Record<string, string>): Promise<boolean> {
		const sql = this.#sql;
		const t = Date.now();
		const kind = data.kind ?? "";
		// "Something changed, refresh" says the same however often it is said.
		if (kind === "sync") sql.exec("DELETE FROM queue WHERE kind = 'sync' AND session = ?", session);
		const m: Queued = { id: crypto.randomUUID(), data: JSON.stringify(data) };
		sql.exec("INSERT INTO queue (id, session, kind, data, created_at) VALUES (?, ?, ?, ?, ?)", m.id, session, kind, m.data, t);
		sql.exec("DELETE FROM queue WHERE seq NOT IN (SELECT seq FROM queue ORDER BY seq DESC LIMIT ?)", MAX_QUEUED);
		this.#prune(t);
		let sent = false;
		for (const ws of this.ctx.getWebSockets(session)) {
			if (ws.readyState !== WebSocket.OPEN) continue;
			try {
				ws.send(frame(m));
				sent = true;
			} catch {
				// Closing right now: the message waits for the next connect.
			}
		}
		await this.lookBy(t + MAX_QUEUED_MS);
		return sent;
	}

	/**
	 * The session is over (or its phone stopped using the socket): closes its socket and forgets what waited for it. With no
	 * storage and no socket left the object stops existing, so removed phones leave nothing behind.
	 */
	async end(session: string): Promise<void> {
		for (const ws of this.ctx.getWebSockets(session)) close(ws, CLOSE_ENDED, "ended");
		const sql = this.#sql;
		sql.exec("DELETE FROM queue WHERE session = ?", session);
		if (sql.exec("SELECT 1 FROM queue LIMIT 1").toArray().length) return;
		this.#created = false;
		// Both: on a worker with an older compatibility date, deleteAll leaves the alarm.
		await this.ctx.storage.deleteAlarm();
		await this.ctx.storage.deleteAll();
	}

	/** The ids (`data.id`) of the items that wait for this session's phone. */
	waiting(session: string): string[] {
		return this.#sql
			.exec<{ id: string }>("SELECT json_extract(data, '$.id') AS id FROM queue WHERE session = ? AND kind = 'item'", session)
			.toArray()
			.map((r) => r.id);
	}

	/** Forgets waiting items the phone should no longer get (read or gone since they were sent). */
	discard(session: string, itemIds: string[]): void {
		this.#sql.exec(
			"DELETE FROM queue WHERE session = ? AND kind = 'item' AND json_extract(data, '$.id') IN (SELECT value FROM json_each(?))",
			session,
			JSON.stringify(itemIds),
		);
	}

	/** The user may now read only these containers: forgets the waiting items of all others. */
	keepContainers(containers: string[]): void {
		this.#sql.exec(
			"DELETE FROM queue WHERE json_extract(data, '$.container') IS NOT NULL AND json_extract(data, '$.container') NOT IN (SELECT value FROM json_each(?))",
			JSON.stringify(containers),
		);
	}

	override webSocketMessage(_ws: WebSocket, message: string | ArrayBuffer): void {
		if (typeof message !== "string" || message.length > MAX_ACK_CHARS) return;
		let ack: unknown;
		try {
			ack = (JSON.parse(message) as { ack?: unknown } | null)?.ack;
		} catch {
			return;
		}
		if (typeof ack === "string") this.#sql.exec("DELETE FROM queue WHERE id = ?", ack);
	}

	/** Answers the phone's close: on a worker with an older compatibility date the runtime doesn't, and the phone waits. */
	override webSocketClose(ws: WebSocket): void {
		close(ws, 1000, "");
	}

	/** Message contents don't outlive {@link MAX_QUEUED_MS} here even if the phone never comes back. */
	override async alarm(): Promise<void> {
		this.#prune(Date.now());
		const { oldest } = this.#sql.exec<{ oldest: number | null }>("SELECT MIN(created_at) AS oldest FROM queue").one();
		if (oldest !== null) await this.lookBy(oldest + MAX_QUEUED_MS);
	}

	/** Has {@link alarm} run at that time, or before. */
	protected async lookBy(at: number): Promise<void> {
		const set = await this.ctx.storage.getAlarm();
		if (set === null || set > at) await this.ctx.storage.setAlarm(at);
	}

	/** Too old for any message, or past the time it names itself (`data.expiresAt`). */
	#prune(t: number) {
		this.#sql.exec("DELETE FROM queue WHERE created_at <= ? OR CAST(json_extract(data, '$.expiresAt') AS INTEGER) <= ?", t - MAX_QUEUED_MS, t);
	}
}

const frame = (m: Queued) => `{"id":${JSON.stringify(m.id)},"data":${m.data}}`;

function close(ws: WebSocket, code: number, reason: string) {
	try {
		ws.close(code, reason);
	} catch {
		// Already closed.
	}
}

/** The binding every worker that offers the socket has (wrangler.jsonc: durable_objects + a new_sqlite_classes migration). */
export interface PushHubEnv {
	PUSH_HUB: DurableObjectNamespace<PushHub>;
}

export const hubFor = (env: PushHubEnv, deviceId: string) => env.PUSH_HUB.get(env.PUSH_HUB.idFromName(deviceId));

/** Answers the phone's `GET …/push/socket`: call it once the phone is authenticated and is known to use the socket. */
export async function connectSocket(env: PushHubEnv, device: { id: string; sessionId: string }): Promise<Response> {
	const res = await hubFor(env, device.id).fetch("https://push-hub/", { headers: { upgrade: "websocket", [SESSION_HEADER]: device.sessionId } });
	// A response of our own: the middleware around the route adds headers, which a passed-through response refuses.
	return new Response(null, { status: res.status, webSocket: res.webSocket });
}
