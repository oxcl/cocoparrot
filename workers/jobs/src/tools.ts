// The endpoints as the tools of the MCP server. A tool is a Route that agents may call, so there is no second list of what
// an agent can do. docs/jobs/API.md "MCP server"
import type { Agent } from "./caller";
import { mayCall, type AgentRoute, type Route } from "./router";

type Schema = Record<string, unknown>;

export interface Tool {
	name: string;
	description: string;
	inputSchema: { type: "object"; properties: Record<string, Schema>; required: string[]; additionalProperties: false };
	annotations: { readOnlyHint: boolean; destructiveHint: boolean; openWorldHint: false };
}

const yesNo: Schema = { type: "boolean" };
const whole: Schema = { type: "integer" };
const object: Schema = { type: "object" };
const texts: Schema = { type: "array", items: { type: "string" } };
const objects: Schema = { type: "array", items: object };

/** The fields that aren't plain text. */
const TYPES: Record<string, Schema> = {
	...Object.fromEntries(["kinds", "countries", "languages", "skills", "sources", "companies", "avoid", "ids", "reasons", "sections"].map((name) => [name, texts])),
	...Object.fromEntries(["links", "skipped", "contacts", "drafts", "answers", "questions", "entries", "skillGroups", "messages"].map((name) => [name, objects])),
	...Object.fromEntries(["details", "data", "source", "cv", "letter"].map((name) => [name, object])),
	...Object.fromEntries(["looked", "found", "priority"].map((name) => [name, whole])),
	...Object.fromEntries(["sponsor", "enabled", "onCv"].map((name) => [name, yesNo])),
	pay: { type: ["object", "null"] },
	form: { type: ["array", "string"], items: { type: "object", properties: { question: { type: "string" }, required: yesNo, options: texts, max: whole }, required: ["question"] } },
	entryId: { type: ["string", "null"] },
	introId: { type: ["string", "null"] },
	mail: { type: ["object", "null"], properties: { to: { type: "string" }, subject: { type: "string" } } },
};
const RUN: Schema = { type: "string", description: "The id of your open run" };

const isFor = (agent: Agent) => (r: Route): r is AgentRoute => r.access !== "owner" && mayCall(agent, r.access);

/** Fields as a schema, by name with what they mean ("" when nothing is said). */
export const schemasOf = (fields: Record<string, string>): Record<string, Schema> =>
	Object.fromEntries(Object.entries(fields).map(([name, means]) => [name, { ...(TYPES[name] ?? { type: "string" }), ...(means && { description: means }) }]));

/** The fields of its body, with what they mean where the route says so. */
const bodyOf = (route: AgentRoute): Record<string, Schema> => schemasOf({ ...Object.fromEntries((route.takes ?? []).map((name) => [name, ""])), ...route.alsoTakes });

const takesRun = (r: AgentRoute) => !r.aboutRuns && (r.method === "DELETE" || !!r.takes?.length);

export function toolsFor(agent: Agent, routes: readonly Route[]): Tool[] {
	return routes.filter(isFor(agent)).map((r) => {
		const inPath = r.path.includes(":id");
		return {
			name: r.tool,
			description: `${toolNames(r.guide, routes).replace(/\?(?=\w+=)/g, "")}.`,
			inputSchema: {
				type: "object",
				properties: {
					...(inPath && { id: { type: "string" } }),
					...Object.fromEntries((r.query ?? []).map((name) => [name, { type: "string" }])),
					...bodyOf(r),
					...(agent.rights.has("search") && takesRun(r) && { runId: RUN }),
				},
				required: inPath ? ["id"] : [],
				additionalProperties: false,
			},
			annotations: { readOnlyHint: r.method === "GET", destructiveHint: r.method === "PUT" || r.method === "DELETE", openWorldHint: false },
		};
	});
}

/** The request a call of a tool stands for, below /api. Null when this agent has no such tool; a text says what is wrong with the arguments. */
export function requestOf(agent: Agent, routes: readonly Route[], name: string, args: Record<string, unknown>): { method: string; path: string; body?: string } | string | null {
	const route = routes.filter(isFor(agent)).find((r) => r.tool === name);
	const tool = route && toolsFor(agent, [route])[0];
	if (!tool) return null;
	const { properties, required } = tool.inputSchema;
	const unknown = Object.keys(args).filter((a) => !Object.hasOwn(properties, a));
	if (unknown.length) return `${name} takes no ${unknown.join(", ")}. It takes: ${Object.keys(properties).join(", ") || "nothing"}`;
	const { id, ...rest } = args;
	if (required.length && (typeof id !== "string" || !id)) return "id is missing";
	const path = route.path.replace(":id", () => encodeURIComponent(String(id)));
	if (route.method === "POST" || route.method === "PUT") return { method: route.method, path, body: JSON.stringify(rest) };
	const query = new URLSearchParams(Object.entries(rest).flatMap(([k, v]) => (v === null || v === undefined ? [] : [[k, String(v)]])));
	// The guide speaks of tools to who has them.
	if (route.path === "/guide") query.set("as", "tools");
	return { method: route.method, path: query.size ? `${path}?${query}` : path };
}

/** A text for agents that names endpoints (`GET /work`), with the tools in their place. */
export function toolNames(text: string, routes: readonly Route[]): string {
	return text.replace(/(`?)\b(GET|POST|PUT|DELETE) (\/[a-z][\w/:-]*)(?:\?([\w=&]+))?\1/g, (all, _tick, method, path, query) => {
		const route = routes.find((r) => r.method === method && r.path === path);
		if (!route || route.access === "owner") return all;
		return `\`${route.tool}\`${query ? ` (${query.replaceAll("&", ", ")})` : ""}`;
	});
}
