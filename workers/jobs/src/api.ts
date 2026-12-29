import { voiceRoutes } from "@coco/ai-sdk";
import { cocoAuth } from "@coco/auth-sdk";
import { jsonErrorHandler } from "@coco/worker-kit";
import { Hono } from "hono";
import { createAgent } from "./agents";
import { identifyCaller, type Owner } from "./caller";
import { chatRoutes } from "./chat/routes";
import { controlRoutes } from "./control";
import { resumeRoutes } from "./cv/routes";
import { briefing, getGuide } from "./guide";
import { jobRoutes } from "./jobs/routes";
import { connecting, mcpWithKey } from "./connect";
import { APP } from "./lib";
import { profileRoutes } from "./profile/routes";
import { mount, readWrite, type ApiEnv, type Ctx, type Route } from "./router";
import { todayRoutes } from "./today/routes";
import { workRoutes } from "./work/routes";

/** The address agents call. */
export const apiBase = (base: string): string => `${base}/api`;

const guideRoute: Route = {
	method: "GET",
	path: "/guide",
	access: "any",
	tool: "read_guide",
	guide: "This text. It changes with your rights and with what the owner is looking for, so read it at the start of every run",
	handle: async (c) => c.body(await getGuide(c.env, c.var.caller, c.req.query("agent"), ROUTES, c.req.query("as") === "tools" ? null : apiBase(c.env.BASE_URL)), 200, { "Content-Type": "text/markdown; charset=utf-8" }),
};

const newAgentRoute: Route = {
	method: "POST",
	path: "/agents",
	access: "owner",
	takes: ["name", "rights"],
	handle: async (c: Ctx) => {
		const { agent, key } = await createAgent(c.env, c.var.caller as Owner, (await readWrite(c)).body);
		return c.json({ agent, key, briefing: await briefing(c.env, agent, key, ROUTES, apiBase(c.env.BASE_URL)), mcp: mcpWithKey(c.env.BASE_URL, key) }, 201);
	},
};

/** How an assistant is connected to the MCP server, to read. */
const connectRoute: Route = { method: "GET", path: "/connect", access: "owner", handle: (c) => c.json(connecting(c.env.BASE_URL)) };

/** Every endpoint there is, with who may call it. docs/jobs/API.md */
export const ROUTES: readonly Route[] = [guideRoute, newAgentRoute, connectRoute, ...workRoutes, ...jobRoutes, ...todayRoutes, ...chatRoutes, ...profileRoutes, ...resumeRoutes, ...controlRoutes];

/** The API: the phone and the web app use it as the owner, agents with their keys. */
export const api = new Hono<ApiEnv>();

// Coco Auth: a Bearer access token (the phone), an API key (agents) or the web's cookies. Sessions must have been
// opened for jobs. Then only the owner and the agents pass.
api.use("*", cocoAuth({ app: APP }));
api.use("*", identifyCaller);
api.route("/transcribe", voiceRoutes());
api.onError(jsonErrorHandler());
mount(api, ROUTES);
