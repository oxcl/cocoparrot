// Every endpoint is a Route, and a Route can't be written without saying who may call it. `mount` is the only way
// into the API and checks that before the handler runs, so there is no endpoint anyone forgot to guard.
import type { Identity } from "@coco/auth-sdk";
import { readJsonObject } from "@coco/worker-kit";
import type { Context, Hono } from "hono";
import { isOwner, type Agent, type Caller, type Right } from "./caller";
import { settleAfterChange } from "./jobs/settle";
import { HttpError, type AppEnv } from "./lib";
import { runOf } from "./runs";
import { object } from "./validation";

export type ApiEnv = { Bindings: AppEnv; Variables: { identity: Identity; caller: Caller; route: Route } };
export type Ctx = Context<ApiEnv>;

/** `owner`: only the owner. `any`: the owner and every agent. A list: the owner and agents with at least one of these rights. */
export type Access = "owner" | "any" | readonly Right[];

interface Endpoint {
	method: "GET" | "POST" | "PUT" | "DELETE";
	/** Below /api. */
	path: string;
	/** The fields its JSON body may have, besides `runId`. */
	takes?: readonly string[];
	/** Fields only the owner sends: named in no guide, and refused by what reads them when an agent does. */
	ownerTakes?: readonly string[];
	/** It opens or closes a run, so it belongs to none and takes no `runId`. */
	aboutRuns?: true;
	/** The parts of its query that agents use, besides `runId`. */
	query?: readonly string[];
	/** More fields of its body, with what they mean. */
	alsoTakes?: Record<string, string>;
	handle(c: Ctx): Response | Promise<Response>;
}

/** What agents may call says what it does, for their guide, and has the name of its tool in the MCP server. */
export type AgentRoute = Endpoint & { access: Exclude<Access, "owner">; tool: string; guide: string };
export type Route = AgentRoute | (Endpoint & { access: "owner" });

export function mayCall(caller: Caller, access: Access): boolean {
	if (isOwner(caller) || access === "any") return true;
	return access !== "owner" && access.some((right) => caller.rights.has(right));
}

export function mount(api: Hono<ApiEnv>, routes: readonly Route[]): void {
	for (const route of routes) {
		const { method, path, access, handle } = route;
		api.on(method, path, async (c) => {
			if (!mayCall(c.var.caller, access)) {
				throw new HttpError(403, access === "owner" ? "Only the owner can do this." : `This key may not do this: it needs the right ${[...access].join(" or ")}.`);
			}
			c.set("route", route);
			const res = await (method === "GET" ? handle(c) : toTheEnd(c, handle));
			// What the owner's apps offer "Undo" with.
			if (isOwner(c.var.caller) && c.var.caller.changes.length) res.headers.set("X-Activity", c.var.caller.changes.join(","));
			return res;
		});
	}
}

/** A change with all that follows from it, also when whoever asked for it is gone before it is done: a phone that is put away, a page that is closed. */
function toTheEnd(c: Ctx, handle: Route["handle"]): Promise<Response> {
	const done = (async () => {
		const res = await handle(c);
		if (res.ok) await settleAfterChange(c.env);
		return res;
	})();
	c.executionCtx.waitUntil(done.catch(() => {}));
	return done;
}

/** The `:id` of the path. */
export const idOf = (c: Ctx): string => c.req.param("id")!;

/** The JSON body of a write (only the fields its route takes, and mostly `runId`) and the run it belongs to. `more` are fields it takes this time. */
export async function readWrite(c: Ctx, more: readonly string[] = []): Promise<{ body: Record<string, unknown>; runId: string | null }> {
	const { takes = [], ownerTakes = [], aboutRuns } = c.var.route;
	const { runId, ...body } = object(await readJsonObject(c), "The request", [...ownerTakes, ...takes, ...more, ...(aboutRuns ? [] : ["runId"])]);
	return { body, runId: await runOf(c.env, c.var.caller, runId) };
}

/** The answer of a create: 201, or 200 when a retry found what is there. */
export const made = <T extends object>(c: Ctx, { value, created }: { value: T; created: boolean }) => c.json(value, created ? 201 : 200);

/** The agent calling, for what only agents do. */
export function agentOf(c: Ctx): Agent {
	if (isOwner(c.var.caller)) throw new HttpError(403, "Only agents do this, with their own keys");
	return c.var.caller;
}

/** The run of a delete, which has no body: `?runId=`. */
export const deleteRun = (c: Ctx): Promise<string | null> => runOf(c.env, c.var.caller, c.req.query("runId"));

/** A body of bytes (a file, a recording), at most `max` of them, however it is sent. */
export async function readBytes(c: Ctx, max: number, what: string): Promise<ArrayBuffer> {
	const tooLarge = () => new HttpError(413, `${what} is too large: at most ${max / 1024 / 1024} MB`);
	if (Number(c.req.header("content-length") ?? 0) > max) throw tooLarge();
	const chunks: Uint8Array[] = [];
	let size = 0;
	for await (const chunk of (c.req.raw.body ?? []) as AsyncIterable<Uint8Array>) {
		size += chunk.byteLength;
		if (size > max) throw tooLarge();
		chunks.push(chunk);
	}
	if (!size) throw new HttpError(400, `${what} is empty: send it as the body of the request`);
	const out = new Uint8Array(size);
	let at = 0;
	for (const chunk of chunks) {
		out.set(chunk, at);
		at += chunk.byteLength;
	}
	return out.buffer;
}
