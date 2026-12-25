import { base64url, fromBase64url, HttpError, utf8Decode, utf8Encode } from "@coco/worker-kit";
import type { Context, Env, Handler } from "hono";
import { isTimeZone } from "./dates";
import type { CocoItem, SearchResponse, SearchTier } from "./item";
import { isEmptyQuery, parse, type CocoQuery } from "./query";

/**
 * The search contract every product serves under its API base (docs/SHARED.md §3):
 *
 *   GET <base>/search?q=<raw>&tier=index|upstream&cursor=<opaque>&limit=<1..100, default 30>&container=<optional>&tz=<IANA>
 *   → 200 { q, tier, items: CocoItem[], next: cursor | null }
 *
 * The route validates the request and shapes the answer; the product's adapter only finds items.
 */

export interface SearchContext<E extends Env = Env> {
	/** The request (the product reads its caller, bindings… from it). */
	c: Context<E>;
	/** The query as typed. */
	raw: string;
	/** Opaque position to continue strictly after (index tier only); `decodeCursor` reads what `encodeCursor` wrote. */
	cursor: string | null;
	limit: number;
	/** Only this container (mail: account id, sms: line id), as the client sent it. */
	container: string | null;
	/** The person's time zone (IANA, already checked): where the days of `after:` / `before:` begin. */
	tz: string;
	/** Upstream tier: how long to wait for one source before leaving it out (the adapter has its own default). */
	timeoutMs?: number;
}

export interface SearchAdapter<E extends Env = Env> {
	/** `key:value` keys of this product's own, parsed into `query.extra` (mail: tier, account). */
	extraKeys?: readonly string[];
	/** The product's own database: newest first, at most `limit` items, `next` continuing strictly after the last one. */
	index(query: CocoQuery, ctx: SearchContext<E>): Promise<{ items: CocoItem[]; next: string | null }>;
	/** The provider, through the product (no paging). A product without one answers `tier=upstream` with no items. */
	upstream?(query: CocoQuery, ctx: Omit<SearchContext<E>, "cursor">): Promise<CocoItem[]>;
}

export const DEFAULT_SEARCH_LIMIT = 30;
export const MAX_SEARCH_LIMIT = 100;
const MAX_QUERY = 1000;
const MAX_CONTAINER = 200;

/** A Hono handler serving the search contract with `adapter`: `api.get("/search", searchRoute(adapter))`. */
export function searchRoute<E extends Env = Env>(adapter: SearchAdapter<E>): Handler<E> {
	return async (c) => {
		const raw = c.req.query("q") ?? "";
		if (raw.length > MAX_QUERY) throw new HttpError(400, `q is longer than ${MAX_QUERY} characters`);
		const tierParam = c.req.query("tier") ?? "index";
		if (tierParam !== "index" && tierParam !== "upstream") throw new HttpError(400, "tier must be index or upstream");
		const tier: SearchTier = tierParam;
		const limitParam = c.req.query("limit");
		const limit = limitParam === undefined || limitParam === "" ? DEFAULT_SEARCH_LIMIT : Number(limitParam);
		if (!Number.isInteger(limit) || limit < 1 || limit > MAX_SEARCH_LIMIT) throw new HttpError(400, `limit must be an integer from 1 to ${MAX_SEARCH_LIMIT}`);
		const cursor = c.req.query("cursor") || null;
		if (cursor && tier === "upstream") throw new HttpError(400, "tier=upstream takes no cursor");
		const container = c.req.query("container") || null;
		if (container && container.length > MAX_CONTAINER) throw new HttpError(400, "Bad container");

		const tz = c.req.query("tz") || "UTC";
		if (!isTimeZone(tz)) throw new HttpError(400, "tz must be a time zone like Europe/Berlin");

		const query = parse(raw, adapter.extraKeys);
		const answer = (items: CocoItem[], next: string | null): Response => c.json({ q: raw, tier, items: unique(items), next } satisfies SearchResponse);
		// Nothing asked for is nothing found; a container alone lists it, newest first.
		if (isEmptyQuery(query) && container === null) return answer([], null);
		if (tier === "upstream") {
			const items = adapter.upstream ? await adapter.upstream(query, { c, raw, limit, container, tz }) : [];
			// Several sources answer at once: newest first, whatever order they came back in.
			return answer([...items].sort((a, b) => b.date - a.date), null);
		}
		const page = await adapter.index(query, { c, raw, cursor, limit, container, tz });
		return answer(page.items, page.next);
	};
}

/** Drops repeats (same app and id), keeping the first. */
function unique(items: CocoItem[]): CocoItem[] {
	const seen = new Set<string>();
	return items.filter((i) => {
		const key = `${i.app}/${i.id}`;
		if (seen.has(key)) return false;
		seen.add(key);
		return true;
	});
}

type CursorPart = string | number;

/** An opaque cursor holding the sort key of the last item of a page. */
export function encodeCursor(values: readonly CursorPart[]): string {
	return base64url(utf8Encode(JSON.stringify(values)));
}

/** The values `encodeCursor` stored, checked against `kinds`; anything else is a 400 "Bad cursor". */
export function decodeCursor<const K extends readonly ("string" | "number")[]>(
	cursor: string,
	kinds: K,
): { [I in keyof K]: K[I] extends "number" ? number : string } {
	let values: unknown;
	try {
		values = JSON.parse(utf8Decode(fromBase64url(cursor)));
	} catch {
		throw new HttpError(400, "Bad cursor");
	}
	const ok =
		Array.isArray(values) &&
		values.length === kinds.length &&
		values.every((v, i) => (kinds[i] === "number" ? typeof v === "number" && Number.isFinite(v) : typeof v === "string"));
	if (!ok) throw new HttpError(400, "Bad cursor");
	return values as { [I in keyof K]: K[I] extends "number" ? number : string };
}
