// Everything the agents look for: the searches (searches.ts) and three lists that hold for all of them.
import type { Caller } from "./caller";
import { edit } from "./change";
import type { AppEnv } from "./lib";
import { listSearches, type SavedSearch } from "./searches";
import { json, type Fields, type Target } from "./target";
import { texts } from "./validation";

export const LISTS = ["sources", "companies", "avoid"] as const;
export type SearchLists = Record<(typeof LISTS)[number], string[]>;
export type Search = { searches: SavedSearch[] } & SearchLists;

export const searchListsTarget: Target = {
	type: "searchLists",
	table: "jobs_search_lists",
	fields: Object.fromEntries(LISTS.map((f) => [f, json(f)])),
	stamped: false,
};

async function getLists(env: AppEnv): Promise<SearchLists> {
	const row = (await env.DB.prepare(`SELECT ${LISTS.join(", ")} FROM jobs_search_lists WHERE id = 1`).first<Record<string, string>>())!;
	return Object.fromEntries(LISTS.map((f) => [f, JSON.parse(row[f])])) as SearchLists;
}

export async function getSearch(env: AppEnv): Promise<Search> {
	const [searches, lists] = await Promise.all([listSearches(env), getLists(env)]);
	return { searches, ...lists };
}

/** What counts now: without the searches that are switched off. */
export async function activeSearch(env: AppEnv): Promise<Search> {
	const search = await getSearch(env);
	return { ...search, searches: search.searches.filter((s) => s.enabled) };
}

export async function updateSearchLists(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<Search> {
	const to = Object.fromEntries(LISTS.filter((f) => body[f] !== undefined).map((f) => [f, texts(body[f], f, 300, 300)]));
	await edit(env, caller, searchListsTarget, "1", { ...(await getLists(env)) }, to, { summary: "Changed what holds for every search", runId });
	return getSearch(env);
}
