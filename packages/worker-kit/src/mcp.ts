// A product's tools for assistants, as an MCP server: `mcpServer` answers one JSON-RPC message, `mcpRoutes` puts that on a
// URL, and Coco Assistant asks over RPC (`McpServiceMethods`). It keeps no state: no sessions, no streams.
import { Hono, type Context, type Env, type MiddlewareHandler } from "hono";
import { bodyLimit } from "hono/body-limit";
import { HttpError, jsonErrorHandler } from "./hono";

/** One JSON-RPC message of MCP: what `answer` below returns. */
export interface McpMessage {
	jsonrpc: "2.0";
	id: unknown;
	result?: Record<string, unknown>;
	error?: { code: number; message: string };
}

/**
 * The entrypoint `McpService` of a product with tools for Coco Assistant: its MCP server over a service binding. The calling
 * worker has authenticated the user and vouches for the id, so there is no key; the product still checks that they may use it.
 */
export interface McpServiceMethods {
	/** Answers one JSON-RPC message (`tools/list`, `tools/call`; no handshake needed); null for a notification. */
	answer(userId: number, message: unknown): Promise<McpMessage | null>;
}

type Fields = Record<string, unknown>;
const isObject = (v: unknown): v is Fields => typeof v === "object" && v !== null && !Array.isArray(v);

/** One tool. `C` is what the product gives its tools to work with (its bindings, the user). */
export interface McpTool<C> {
	description: string;
	/** JSON Schema of each argument; a call with any other argument is refused. */
	properties: Fields;
	required: string[];
	/** For the assistant's own guard: does it only read, and can it lose something? */
	annotations: { readOnlyHint: boolean; destructiveHint: boolean };
	/** The answer, as JSON for the model. An HttpError is said to the model, so that it can do better. */
	run(context: C, args: Fields): Promise<unknown>;
}

export interface McpServer<C> {
	/** The answer to one message; null for a notification, which wants none. */
	answer(context: C, message: unknown): Promise<McpMessage | null>;
}

const VERSIONS = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];

class RpcError extends Error {
	constructor(
		readonly code: number,
		message: string,
	) {
		super(message);
	}
}

export function mcpServer<C>({ name, title, instructions, tools }: { name: string; title: string; instructions: string; tools: Record<string, McpTool<C>> }): McpServer<C> {
	async function callTool(context: C, { name, arguments: args = {} }: Fields): Promise<Fields> {
		if (typeof name !== "string" || !Object.hasOwn(tools, name)) throw new RpcError(-32602, "There is no such tool");
		if (!isObject(args)) throw new RpcError(-32602, "arguments must be an object");
		const tool = tools[name];
		const says = (text: string, isError: boolean) => ({ content: [{ type: "text", text }], isError });
		const unknown = Object.keys(args).find((key) => !Object.hasOwn(tool.properties, key));
		if (unknown !== undefined) return says(`${name} has no argument ${unknown.slice(0, 60)}`, true);
		try {
			return says(JSON.stringify(await tool.run(context, args)), false);
		} catch (err) {
			if (err instanceof HttpError) return says(err.message, true);
			throw err;
		}
	}

	async function resultOf(context: C, method: string, params: Fields): Promise<Fields> {
		switch (method) {
			case "initialize": {
				const asked = String(params.protocolVersion);
				return { protocolVersion: VERSIONS.includes(asked) ? asked : VERSIONS[0], capabilities: { tools: {} }, serverInfo: { name, title, version: "1.0.0" }, instructions };
			}
			case "ping":
				return {};
			case "tools/list":
				return {
					tools: Object.entries(tools).map(([name, { description, properties, required, annotations }]) => ({
						name,
						description,
						inputSchema: { type: "object", properties, required, additionalProperties: false },
						annotations: { ...annotations, openWorldHint: false },
					})),
				};
			case "tools/call":
				return callTool(context, params);
			default:
				throw new RpcError(-32601, "Method not found");
		}
	}

	return {
		async answer(context, message) {
			const failed = (id: unknown, code: number, text: string) => ({ jsonrpc: "2.0" as const, id, error: { code, message: text } });
			if (!isObject(message) || message.jsonrpc !== "2.0" || typeof message.method !== "string") return failed(null, -32600, "Send one JSON-RPC 2.0 request");
			if (message.id === undefined) return null;
			try {
				return { jsonrpc: "2.0", id: message.id, result: await resultOf(context, message.method, isObject(message.params) ? message.params : {}) };
			} catch (err) {
				if (err instanceof RpcError) return failed(message.id, err.code, err.message);
				throw err;
			}
		},
	};
}

/** `app.route("/mcp", mcpRoutes(cocoAuth({ app }), (c, message) => …))`: the server for assistants with a Coco Auth API key. */
export function mcpRoutes<E extends Env>(auth: MiddlewareHandler<any>, answer: (c: Context<E>, message: unknown) => Promise<McpMessage | null>): Hono<E> {
	const mcp = new Hono<E>();
	mcp.onError(jsonErrorHandler());
	mcp.use("*", bodyLimit({ maxSize: 256 * 1024, onError: (c) => c.json({ error: "Request body too large" }, 413) }));
	// Only a key in the header counts, never a browser's cookies: so it makes no difference which site a request comes from.
	mcp.use("*", async (c, next) => {
		if (!/^Bearer\s+\S+\s*$/i.test(c.req.header("Authorization") ?? "")) return c.json({ error: "unauthenticated" }, 401, { "WWW-Authenticate": 'Bearer realm="coco"' });
		return next();
	});
	mcp.use("*", auth);
	mcp.post("/", async (c) => {
		const message: unknown = await c.req.json().catch(() => undefined);
		if (message === undefined) return c.json({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "This isn't JSON" } }, 400);
		const answered = await answer(c, message);
		return answered ? c.json(answered) : c.body(null, 202);
	});
	// There is no stream to open and no session to end.
	mcp.all("/", (c) => c.json({ error: "Send requests with POST" }, 405, { Allow: "POST" }));
	return mcp;
}
