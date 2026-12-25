// Which list the visitor is in: everyone or the starred ones, and what they searched for. It travels in the links, so a
// person opens beside the list they were picked from and "back" returns to it.
import type { Ctx } from "./view";

export interface Where {
	starred: boolean;
	q: string;
}

export const whereOf = (c: Ctx): Where => ({
	starred: c.req.path === "/starred" || c.req.query("list") === "starred",
	q: (c.req.query("q") ?? "").trim().slice(0, 100),
});

const withQuery = (path: string, params: Record<string, string>) => {
	const query = new URLSearchParams(Object.entries(params).filter(([, v]) => v)).toString();
	return query ? `${path}?${query}` : path;
};

/** The list itself. */
export const listAt = (w: Where, more: Record<string, string> = {}) => withQuery(w.starred ? "/starred" : "/", { q: w.q, ...more });

/** Someone in that list. */
export const personAt = (id: string, w: Where, more: Record<string, string> = {}) => withQuery(`/people/${id}`, { list: w.starred ? "starred" : "", q: w.q, ...more });
