/** Which list a page shows (view, typed words, filters, page), how it is addressed, and the dates it is read in. */
import { isTimeZone } from "@coco/items";
import { filterParams, readFilters, today, wireQuery, type Filters } from "@coco/web-ui";
import type { Context } from "hono";
import { getCookie } from "hono/cookie";
import type { WebEnv } from "./layout";

/** Conversation links carry it along so the same list stays beside the conversation. */
export interface ListRef {
	view: string;
	q: string;
	filters: Filters;
	before?: string;
	/** The list shows AI results (coco.js brings them back). */
	ai?: boolean;
}

export const listRef = (params: URLSearchParams, view = params.get("view") || "inbox"): ListRef => ({
	view,
	q: params.get("q") ?? "",
	filters: readFilters(params),
	before: params.get("before") || undefined,
	ai: params.has("ai"),
});

export const query = (params: Record<string, string | undefined>) => {
	const s = new URLSearchParams(Object.entries(params).filter((e): e is [string, string] => !!e[1])).toString();
	return s && `?${s}`;
};

/** The parameters that say what the list shows, besides its view. */
export const listParams = ({ q, filters, before, ai }: ListRef): Record<string, string | undefined> => ({
	q,
	...filterParams(filters),
	before,
	ai: ai ? "1" : undefined,
});

export const listHref = (list: ListRef) => `/v/${encodeURIComponent(list.view)}${query(listParams(list))}`;

export const convPath = (r: { lineId: number; addressKey: string }) => `/c/${r.lineId}/${encodeURIComponent(r.addressKey)}`;

export const convHref = (r: { lineId: number; addressKey: string }, list: ListRef) =>
	convPath(r) + query({ view: list.view === "inbox" ? undefined : list.view, ...listParams(list) });

/** The person's time zone: what coco.js saw in their browser, else where Cloudflare places them. */
export function timeZone(c: Context<WebEnv>): string {
	const tz = getCookie(c, "tz") || (c.req.raw.cf?.timezone as string | undefined);
	return tz && isTimeZone(tz) ? tz : "UTC";
}

/** The typed words and filters as the query the server reads. */
export const wire = (list: ListRef, tz: string) => wireQuery(list.q, list.filters, today(tz));
