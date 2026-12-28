import type { Owner } from "../caller";
import { made, readWrite, type Route } from "../router";
import { ask, getChat } from "./chat";

export const chatRoutes: Route[] = [
	{ method: "GET", path: "/chat", access: "owner", handle: async (c) => c.json({ chat: await getChat(c.env, c.var.caller as Owner) }) },
	{ method: "POST", path: "/chat", access: "owner", takes: ["id", "text"], handle: async (c) => made(c, await ask(c.env, c.var.caller as Owner, (await readWrite(c)).body)) },
];
