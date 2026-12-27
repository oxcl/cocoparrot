import type { Owner } from "../caller";
import { idOf, readWrite, type Ctx, type Route } from "../router";
import { act, ACTION_NAMES, takesOf } from "./actions";
import { reminders } from "./due";
import { getToday } from "./today";

/** The caller of an `owner` route. */
const owner = (c: Ctx) => c.var.caller as Owner;

export const todayRoutes: Route[] = [
	{ method: "GET", path: "/today", access: "owner", handle: async (c) => c.json(await getToday(c.env, owner(c))) },
	{ method: "POST", path: "/today/more", access: "owner", handle: async (c) => c.json(await getToday(c.env, owner(c), true)) },
	{ method: "GET", path: "/reminders", access: "owner", handle: async (c) => c.json({ jobs: await reminders(c.env) }) },
	...ACTION_NAMES.map(
		(name): Route => ({
			method: "POST",
			path: `/today/:id/${name}`,
			access: "owner",
			takes: takesOf(name),
			handle: async (c) => {
				const more = await act(c.env, owner(c), idOf(c), name, takesOf(name).length ? (await readWrite(c)).body : {});
				return c.json({ ok: true, ...more });
			},
		}),
	),
];
