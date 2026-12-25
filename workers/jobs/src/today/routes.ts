import type { Owner } from "../caller";
import { idOf, readWrite, type Ctx, type Route } from "../router";
import { act, ACTIONS, type ActionName } from "./actions";
import { getToday } from "./today";

/** The caller of an `owner` route. */
const owner = (c: Ctx) => c.var.caller as Owner;

export const todayRoutes: Route[] = [
	{ method: "GET", path: "/today", access: "owner", handle: async (c) => c.json(await getToday(c.env, owner(c))) },
	{ method: "POST", path: "/today/more", access: "owner", handle: async (c) => c.json(await getToday(c.env, owner(c), true)) },
	...(Object.keys(ACTIONS) as ActionName[]).map(
		(name): Route => ({
			method: "POST",
			path: `/today/:id/${name}`,
			access: "owner",
			takes: ACTIONS[name].takes,
			handle: async (c) => {
				const more = await act(c.env, owner(c), idOf(c), name, ACTIONS[name].takes.length ? (await readWrite(c)).body : {});
				return c.json({ ok: true, ...more });
			},
		}),
	),
];
