// `POST <base>/search/agent`, mounted by a product behind its own cocoAuth:
//   api.post("/search/agent", agenticSearchRoute(searchAdapter))
// Answers NDJSON: progress lines and found results as they come, then exactly one result or error. Blank lines keep the connection alive. A client that
// goes away stops the run. docs/ai/API.md
import type { Identity } from "@coco/auth-sdk";
import { isTimeZone, parse } from "@coco/items";
import { HttpError, readJsonObject } from "@coco/worker-kit";
import type { Env, Handler } from "hono";
import type { AgentError } from "./agent";
import { agenticSearch, type AgentSearchAdapter, type Person } from "./search-agent";
import type { AiBinding } from "./types";

export interface AgentRouteOptions {
	timeoutMs?: number;
	keepAliveMs?: number;
}

/** Often, because a gone client is sometimes only noticed when a write to it fails: no model call should be spent on it. */
const KEEP_ALIVE_MS = 1000;
const MAX_BODY_BYTES = 1024 * 1024;
const MAX_QUERY = 1000;
const MAX_PEOPLE = 3000;
const MAX_ADDRESSES = 20;

const MESSAGES: Record<Exclude<AgentError, "aborted">, string> = {
	ai_off: "AI is turned off. You can turn it on in Coco Cloud.",
	ai_unavailable: "The AI isn't answering right now.",
	ai_used_up: "What your AI plan allows is used up for now.",
	ai_failed: "The AI search didn't get to a result. Try again, or with other words.",
	ai_timeout: "The AI search took too long.",
};

const isText = (v: unknown, max: number): v is string => typeof v === "string" && v.length <= max;

function readPeople(value: unknown): Person[] {
	if (value === undefined || value === null) return [];
	if (!Array.isArray(value) || value.length > MAX_PEOPLE) throw new HttpError(400, `people must be a list of at most ${MAX_PEOPLE}`);
	return value.map((p: unknown) => {
		const { name, addresses } = (p ?? {}) as { name?: unknown; addresses?: unknown };
		if (!isText(name, 200) || !Array.isArray(addresses) || addresses.length > MAX_ADDRESSES || !addresses.every((a) => isText(a, 200)))
			throw new HttpError(400, "people entries are { name, addresses: [text] }");
		return { name, addresses: addresses as string[] };
	});
}

export function agenticSearchRoute<E extends Env = Env>(adapter: AgentSearchAdapter<E>, options: AgentRouteOptions = {}): Handler<E> {
	return async (c) => {
		const ai = (c.env as { AI?: AiBinding }).AI;
		if (!ai) return c.json({ error: "ai_off", message: "This server isn't set up for AI search" }, 501);
		const body = await readJsonObject<{ q?: unknown; tz?: unknown; people?: unknown; container?: unknown }>(c, { maxBytes: MAX_BODY_BYTES });
		const { q, tz = "UTC", container = null } = body;
		if (!isText(q, MAX_QUERY) || !q.trim()) throw new HttpError(400, `q must be a text of at most ${MAX_QUERY} characters`);
		if (typeof tz !== "string" || !isTimeZone(tz)) throw new HttpError(400, "tz must be a time zone like Europe/Berlin");
		if (container !== null && !isText(container, 200)) throw new HttpError(400, "Bad container");
		const people = readPeople(body.people);
		const userId = (c.get("identity" as never) as Identity).userId;
		// A container that doesn't exist or isn't the caller's is an ordinary 4xx, before the stream starts.
		await adapter.index(parse("", adapter.extraKeys), { c, raw: "", cursor: null, limit: 1, container: container || null, tz });

		const stop = new AbortController();
		// Aborts when the client disconnects (Workers: the `enable_request_signal` compatibility flag).
		const gone = c.req.raw.signal;
		gone.addEventListener("abort", () => stop.abort());
		if (gone.aborted) stop.abort();
		const encoder = new TextEncoder();
		let keepAlive: ReturnType<typeof setInterval> | undefined;
		const stream = new ReadableStream<Uint8Array>({
			start(controller) {
				const write = (text: string) => {
					if (stop.signal.aborted) return;
					try {
						controller.enqueue(encoder.encode(text));
					} catch {
						stop.abort(); // the client is gone
					}
				};
				const send = (line: object) => write(`${JSON.stringify(line)}\n`);
				keepAlive = setInterval(() => write("\n"), options.keepAliveMs ?? KEEP_ALIVE_MS);
				const run = agenticSearch({
					adapter,
					context: { c, tz },
					q,
					people,
					container: container || null,
					step: (req) => ai.step({ ...req, userId, feature: "search" }),
					signal: stop.signal,
					timeoutMs: options.timeoutMs,
					onProgress: (step, text) => send({ type: "progress", step, text }),
					onFound: (items) => send({ type: "found", items }),
				})
					.then((outcome) => {
						if (outcome.ok) send({ type: "result", ...outcome.value });
						else if (outcome.error !== "aborted") send({ type: "error", error: outcome.error, message: MESSAGES[outcome.error] });
					})
					.catch((e) => {
						console.error("agentic search failed", e instanceof Error ? e.name : "unknown");
						send({ type: "error", error: "ai_failed", message: MESSAGES.ai_failed });
					})
					.finally(() => {
						if (keepAlive !== undefined) clearInterval(keepAlive);
						try {
							controller.close();
						} catch {
							// cancelled
						}
					});
				try {
					c.executionCtx.waitUntil(run);
				} catch {
					// no execution context outside a Worker (tests)
				}
			},
			cancel() {
				stop.abort();
				if (keepAlive !== undefined) clearInterval(keepAlive);
			},
		});
		return new Response(stream, { headers: { "Content-Type": "application/x-ndjson; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" } });
	};
}
