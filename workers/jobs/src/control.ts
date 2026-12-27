// The endpoints of Control and Settings: the history and its undo, the search, agents, settings, phones.
import { listActivity } from "./activity";
import { countAgents, isAssisted, listAgents, revokeAgent, updateAgent } from "./agents";
import { isOwner, type Owner } from "./caller";
import { connectPhone, listDevices, registerDevice, removeDevice } from "./devices";
import { HttpError } from "./lib";
import { notify } from "./push";
import { deleteRun, idOf, made, readWrite, type Ctx, type Route } from "./router";
import { getSearch, LISTS, updateSearchLists } from "./search";
import { addSearch, CURRENCIES, deleteSearch, PAY_HINTS, PERIODS, SEARCH_FIELDS, updateSearch, WORKPLACES } from "./searches";
import { getSettings, SETTINGS_FIELDS, updateSettings } from "./settings";
import { undo } from "./undo";
import { getWebsiteHook, sendToWebsite, setWebsiteHook } from "./website";

/** The caller of an `owner` route. */
const owner = (c: Ctx) => c.var.caller as Owner;

export const controlRoutes: Route[] = [
	{ method: "GET", path: "/me", access: "owner", handle: async (c) => c.json({ user: { id: owner(c).userId, username: owner(c).username }, agents: await countAgents(c.env), assisted: await isAssisted(c.env), ai: !!c.env.AI, files: !!c.env.FILES }) },

	{
		method: "GET",
		path: "/activity",
		access: ["manage"],
		tool: "read_activity",
		query: ["filter", "job", "run", "before"],
		guide: "The history, newest first, 50 a page. ?filter=all, runs, found, skipped, emails or errors; ?job= and ?run= narrow it to one; ?before= is the `next` of the page before",
		handle: async (c) => c.json(await listActivity(c.env, c.var.caller, { filter: c.req.query("filter"), job: c.req.query("job"), run: c.req.query("run"), before: c.req.query("before") })),
	},
	{
		method: "POST",
		path: "/activity/:id/undo",
		access: "owner",
		handle: async (c) => {
			if (!/^\d{1,15}$/.test(idOf(c))) throw new HttpError(404, "No such activity");
			return c.json({ activity: await undo(c.env, owner(c), Number(idOf(c))) });
		},
	},

	{
		method: "GET",
		path: "/search",
		access: "any",
		tool: "read_search",
		guide: "What to look for: the searches, and the lists `sources`, `companies` and `avoid` that hold for all of them. Leave a search with enabled false alone",
		handle: async (c) => c.json({ ...(await getSearch(c.env)), ...(isOwner(c.var.caller) && { payHints: PAY_HINTS }) }),
	},
	{
		method: "PUT",
		path: "/search",
		access: ["manage"],
		tool: "change_search_lists",
		guide: "Changes what holds for every search; send only the lists that change. A list replaces the old list",
		takes: LISTS,
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateSearchLists(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "POST",
		path: "/searches",
		access: ["manage"],
		tool: "add_search",
		guide: `Adds a search: one thing to look for. kinds, countries and languages are lists of texts, empty for any; workplace: ${WORKPLACES.join(", ")}; pay: null or { amount, currency (${CURRENCIES.join(", ")}), per (${PERIODS.join(", ")}) }; sponsor and enabled: true or false`,
		takes: SEARCH_FIELDS,
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addSearch(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "PUT",
		path: "/searches/:id",
		access: ["manage"],
		tool: "change_search",
		guide: "Changes a search; send only the fields that change",
		takes: SEARCH_FIELDS,
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateSearch(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/searches/:id",
		access: ["manage"],
		tool: "delete_search",
		guide: "Deletes a search",
		handle: async (c) => {
			await deleteSearch(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},

	{ method: "GET", path: "/agents", access: "owner", handle: async (c) => c.json({ agents: await listAgents(c.env) }) },
	{ method: "PUT", path: "/agents/:id", access: "owner", takes: ["name", "rights"], handle: async (c) => c.json(await updateAgent(c.env, owner(c), idOf(c), (await readWrite(c)).body)) },
	{
		method: "DELETE",
		path: "/agents/:id",
		access: "owner",
		handle: async (c) => {
			await revokeAgent(c.env, owner(c), idOf(c));
			return c.json({ ok: true });
		},
	},

	{ method: "GET", path: "/settings", access: "owner", handle: async (c) => c.json(await getSettings(c.env)) },
	{ method: "PUT", path: "/settings", access: "owner", takes: SETTINGS_FIELDS, handle: async (c) => c.json(await updateSettings(c.env, owner(c), (await readWrite(c)).body)) },

	{ method: "GET", path: "/website-hook", access: "owner", handle: async (c) => c.json(await getWebsiteHook(c.env)) },
	{ method: "PUT", path: "/website-hook", access: "owner", takes: ["url"], handle: async (c) => c.json(await setWebsiteHook(c.env, (await readWrite(c)).body)) },
	{ method: "POST", path: "/website-hook/send", access: "owner", handle: async (c) => c.json(await sendToWebsite(c.env)) },

	{ method: "GET", path: "/devices", access: "owner", handle: async (c) => c.json({ devices: await listDevices(c.env) }) },
	/** A phone signing in or choosing how it is notified: { installationId, name, push: { transport, token? } }. */
	{
		method: "POST",
		path: "/devices",
		access: "owner",
		takes: ["installationId", "name", "push"],
		handle: async (c) => registerDevice(c.env, owner(c), (await readWrite(c)).body),
	},
	{
		method: "DELETE",
		path: "/devices/:id",
		access: "owner",
		handle: async (c) => {
			await removeDevice(c.env, idOf(c));
			return c.json({ ok: true });
		},
	},
	/** The connection of a phone that chose `socket`. */
	{ method: "GET", path: "/push/socket", access: "owner", handle: (c) => connectPhone(c.env, owner(c), c.req.raw) },
	/** Sends a notification to the owner's phones now: the way to find out that they arrive. */
	{ method: "POST", path: "/test-push", access: "owner", handle: async (c) => c.json({ devices: await notify(c.env, "test", "This is a test. Coco Jobs can reach this phone.") }) },
];
