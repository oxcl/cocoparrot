/**
 * Live updates (docs/SHARED.md §13): what changes on one device shows on every other open screen at once, and nothing
 * polls. One Durable Object per person and app holds the sockets of their open screens. It hibernates between changes
 * (an idle socket costs nothing) and never sees content: it only says that something changed, and a screen then asks for
 * it the usual way, with the usual checks.
 *
 * On the wire, server → screen: `{"rev":N}` on connecting, `{"rev":N,"after":M,"topics":[…]}` on a change, and "ping" →
 * "pong:N". N is the time of the person's latest change, always growing; M is the one before it. A screen that knows less
 * than N asks again; one that knows less than M has missed something and asks for everything.
 */
import { DurableObject } from "cloudflare:workers";

/** This sign-in is over: the screen must not come back with it. */
export const CLOSE_ENDED = 4001;
/** How long a socket is trusted before Coco Auth is asked again whether its sign-in still holds. */
export const TRUSTED_MS = 5 * 60_000;

/** The header the worker names the connecting session in (set by {@link connectLive}, never by the screen). */
const SESSION_HEADER = "x-coco-session";

/** The binding every worker with live screens has (wrangler.jsonc: durable_objects + a new_sqlite_classes migration). */
export interface LiveEnv {
	LIVE_HUB: DurableObjectNamespace<LiveHub>;
	AUTH: { liveCredentials(req: { sessionIds?: string[] }): Promise<{ sessionIds: string[] }> };
}

/** What a socket carries through hibernation. */
interface Screen {
	session: string;
	checkedAt: number;
}

export class LiveHub extends DurableObject<LiveEnv> {
	#rev: number;

	constructor(ctx: DurableObjectState, env: LiveEnv) {
		super(ctx, env);
		// Also runs on waking up: the answer to pings must go on from what is stored.
		this.#rev = ctx.storage.kv.get<number>("rev") ?? 0;
		this.#answerPings();
	}

	/** Answered by the runtime itself, so a keep-alive never wakes this object, and still tells a screen that it missed something. */
	#answerPings() {
		this.ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", `pong:${this.#rev}`));
	}

	override fetch(request: Request): Response {
		const session = request.headers.get(SESSION_HEADER);
		if (!session || request.headers.get("upgrade")?.toLowerCase() !== "websocket") return new Response("Expected a WebSocket", { status: 426 });
		const { 0: screen, 1: server } = new WebSocketPair();
		this.ctx.acceptWebSocket(server, [session]);
		server.serializeAttachment({ session, checkedAt: Date.now() } satisfies Screen);
		server.send(JSON.stringify({ rev: this.#rev }));
		return new Response(null, { status: 101, webSocket: screen });
	}

	/** Something this person sees has changed. */
	async changed(topics: string[]): Promise<void> {
		const after = this.#rev;
		this.#rev = Math.max(Date.now(), after + 1);
		this.ctx.storage.kv.put("rev", this.#rev);
		this.#answerPings();
		const says = JSON.stringify({ rev: this.#rev, after, topics });
		await this.#closeEnded();
		for (const ws of this.ctx.getWebSockets()) {
			try {
				ws.send(says);
			} catch {
				// Closing right now: it hears it on connecting again.
			}
		}
	}

	/** Ends the sockets of a sign-in that is over, or all of them. */
	end(session?: string): void {
		for (const ws of this.ctx.getWebSockets(session)) close(ws, CLOSE_ENDED, "ended");
	}

	/** A sign-in can end in Coco Auth without a word to this app. */
	async #closeEnded(): Promise<void> {
		const t = Date.now();
		const due = this.ctx.getWebSockets().map((ws) => ({ ws, screen: ws.deserializeAttachment() as Screen })).filter((s) => t - s.screen.checkedAt >= TRUSTED_MS);
		if (!due.length) return;
		let alive: Set<string>;
		try {
			alive = new Set((await this.env.AUTH.liveCredentials({ sessionIds: [...new Set(due.map((s) => s.screen.session))] })).sessionIds);
		} catch (err) {
			// They learn only that there is something to ask for, and asking checks the sign-in: the next change looks again.
			console.error("live: sign-ins not checked", String(err));
			return;
		}
		for (const { ws, screen } of due) {
			if (alive.has(screen.session)) ws.serializeAttachment({ ...screen, checkedAt: t } satisfies Screen);
			else close(ws, CLOSE_ENDED, "ended");
		}
	}

	/** Screens have nothing to say here. */
	override webSocketMessage(): void {}
}

function close(ws: WebSocket, code: number, reason: string) {
	try {
		ws.close(code, reason);
	} catch {
		// Already closed.
	}
}

const hubOf = (env: LiveEnv, userId: number) => env.LIVE_HUB.get(env.LIVE_HUB.idFromName(String(userId)));

/**
 * Answers a screen's `GET …/live`: call it once the request is authenticated. `userId` is the id the app passes to
 * {@link changed}. Only a sign-in gets a socket, never an API key.
 */
export async function connectLive(env: LiveEnv, request: Request, userId: number, sessionId: string | undefined): Promise<Response> {
	if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") return Response.json({ error: "Expected a WebSocket upgrade" }, { status: 426 });
	if (!sessionId) return Response.json({ error: "Live updates are for sign-ins, not for API keys" }, { status: 403 });
	// Browsers send cookies along with a socket that another site opens; they also say which site it was.
	const origin = request.headers.get("origin");
	if (origin !== null && URL.parse(origin)?.host !== new URL(request.url).host) return Response.json({ error: "csrf_rejected" }, { status: 403 });
	const res = await hubOf(env, userId).fetch("https://live-hub/", { headers: { upgrade: "websocket", [SESSION_HEADER]: sessionId } });
	// A response of our own: the middleware around the route adds headers, which a passed-through response refuses.
	return new Response(null, { status: res.status, webSocket: res.webSocket });
}

const RETRY_AFTER_MS = [100, 1000];

/**
 * Tells every open screen of these people that something they see has changed: call it after the change is committed, in
 * `waitUntil`. `topics` say what about, in the app's own words; none means everything. Never throws: the change itself
 * has been made.
 */
export async function changed(env: LiveEnv, userIds: Iterable<number>, topics: string[] = []): Promise<void> {
	await Promise.all(
		[...new Set(userIds)].map(async (id) => {
			for (let tried = 0; ; tried++) {
				try {
					return await hubOf(env, id).changed(topics);
				} catch (err) {
					if (tried === RETRY_AFTER_MS.length) return console.error("live: change not announced", String(err));
					await new Promise((r) => setTimeout(r, RETRY_AFTER_MS[tried]));
				}
			}
		}),
	);
}

/** Closes the open screens of a sign-in that ended here, or of the whole person. Never throws. */
export async function endLive(env: LiveEnv, userId: number, sessionId?: string): Promise<void> {
	await hubOf(env, userId).end(sessionId).catch((err) => console.error("live: screens not closed", String(err)));
}
