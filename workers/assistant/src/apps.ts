// The Coco apps that the assistant can use: their MCP servers, over service bindings. docs/assistant/API.md "Apps"
import type { McpServiceMethods } from "@coco/worker-kit";
import type { AppEnv } from "./lib";

const TIMEOUT_MS = 20_000;
const MAX_PAGES = 10;
const MAX_RESULT_CHARS = 50_000;

interface Tool {
	name: string;
	description?: string;
	inputSchema: object;
	annotations?: { readOnlyHint?: boolean; destructiveHint?: boolean };
}

export interface App {
	name: string;
	title: string;
	service: McpServiceMethods;
	/** It may also change and delete what exists. Without this, those tools aren't offered. */
	mayChange?: true;
}

/** What a tool answers: a text, or also pictures, as OpenAI takes them. */
export type ToolOutput = string | ({ type: "input_text"; text: string } | { type: "input_image"; image_url: string })[];

/** What a connected app offers the text model. */
export interface Offered {
	/** What the app says about itself, and what is missing. */
	about: string;
	tools: { name: string; description: string; parameters: object; call: (args: object) => Promise<ToolOutput> }[];
}

/** Has every use of these tools kept by `begin`, which gives what to call with what came of it. */
export const recorded = ({ about, tools }: Offered, begin: (name: string, input: object) => (ok: boolean, output: string) => void): Offered => ({
	about,
	tools: tools.map((t) => ({
		...t,
		call: async (args) => {
			const done = begin(t.name, args);
			try {
				const output = await t.call(args);
				const text = typeof output === "string" ? output : output.map((o) => (o.type === "input_text" ? o.text : "(a picture)")).join("\n");
				done(!text.startsWith("Failed: "), text);
				return output;
			} catch (e) {
				done(false, (e as Error).message);
				throw e;
			}
		},
	})),
});

/**
 * To connect an app: its binding in wrangler.jsonc and lib.ts, and a line here. Only Coco's own apps belong here: what they say
 * about their tools (what is read-only, say) is believed.
 */
export const appsOf = (env: AppEnv): App[] => [
	{ name: "birthday", title: "Coco Birthday", service: env.BIRTHDAY },
	// The owner's decision, until there is the fingerprint.
	{ name: "calendar", title: "Coco Calendar", service: env.CALENDAR, mayChange: true },
];

/** In the other apps, changing or deleting what exists waits for the fingerprint (docs/assistant/GUARD.md). A tool that doesn't say counts as doing that. */
const harmless = ({ annotations: a }: Tool) => a?.readOnlyHint === true || a?.destructiveHint === false;

/** Asks an app what it can do. An app that doesn't answer is only missing. */
export async function offeredBy(app: App, userId: number): Promise<Offered> {
	try {
		const [{ instructions }, all] = await Promise.all([request(app, userId, "initialize", { protocolVersion: "2025-11-25", capabilities: {}, clientInfo: { name: "coco-assistant", version: "1.0.0" } }), listTools(app, userId)]);
		const tools = app.mayChange ? all : all.filter(harmless);
		return {
			about: [`${app.title} (tools ${app.name}__…): ${instructions ?? ""}`, tools.length < all.length && `It can also change or delete things, which you can't do yet: the user does that in ${app.title}.`].filter(Boolean).join("\n"),
			tools: tools.map((t) => ({
				// What OpenAI takes as a name.
				name: `${app.name}__${t.name}`.replace(/[^\w-]/g, "_").slice(0, 64),
				description: t.description ?? "",
				parameters: t.inputSchema,
				call: (args) => callTool(app, userId, t.name, args),
			})),
		};
	} catch (e) {
		console.error("app", app.name, e);
		return { about: `${app.title} can't be used right now (${(e as Error).message}).`, tools: [] };
	}
}

async function listTools(app: App, userId: number): Promise<Tool[]> {
	const tools: Tool[] = [];
	let cursor: string | undefined;
	for (let page = 0; page < MAX_PAGES; page++) {
		const result = await request(app, userId, "tools/list", cursor === undefined ? {} : { cursor });
		tools.push(...result.tools);
		cursor = result.nextCursor;
		if (cursor === undefined) return tools;
	}
	throw new Error("The list of tools doesn't end");
}

async function callTool(app: App, userId: number, name: string, args: object): Promise<string> {
	const { content = [], structuredContent, isError } = await request(app, userId, "tools/call", { name, arguments: args });
	const texts = content.map((c: any) => (c.type === "text" ? c.text : `[${c.type}, which you can't see]`)).join("\n");
	const text = texts || JSON.stringify(structuredContent ?? "Done");
	return `${isError ? "Failed: " : ""}${text.length > MAX_RESULT_CHARS ? `${text.slice(0, MAX_RESULT_CHARS)}\n[cut off here: ask for less]` : text}`;
}

/** One JSON-RPC request for this user; the result, or an error with what the app said. */
async function request(app: App, userId: number, method: string, params: Record<string, unknown> = {}): Promise<any> {
	const late = new Promise<never>((_, no) => AbortSignal.timeout(TIMEOUT_MS).addEventListener("abort", (e) => no((e.target as AbortSignal).reason)));
	const answer = await Promise.race([app.service.answer(userId, { jsonrpc: "2.0", id: 1, method, params }), late]);
	if (!answer?.result) throw new Error(`${app.title}: ${answer?.error?.message ?? "no answer"}`);
	return answer.result;
}
