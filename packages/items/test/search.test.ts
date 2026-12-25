import { jsonErrorHandler } from "@coco/worker-kit";
import { Hono } from "hono";
import { describe, expect, it } from "vitest";
import { decodeCursor, encodeCursor, normalize, parse, searchRoute, type CocoItem, type CocoQuery, type SearchAdapter } from "../src";

const items: CocoItem[] = Array.from({ length: 75 }, (_, i) => ({
	app: "test",
	id: String(i),
	container: String(i % 3),
	containerName: `box ${i % 3}`,
	thread: `t${i}`,
	date: 1000 + Math.floor(i / 7), // many equal dates
	title: i % 2 ? "Café meeting" : "علي",
	who: "someone",
	snippet: "",
	unread: i % 5 === 0,
	fromMe: false,
	data: {},
}));
const newestFirst = [...items].sort((a, b) => b.date - a.date || Number(b.id) - Number(a.id));
const matches = (q: CocoQuery, i: CocoItem) =>
	q.terms.every((t) => normalize(i.title).includes(t)) && (!q.unread || i.unread) && (!q.extra.box || q.extra.box.includes(i.container));

const seen: { query: CocoQuery; container: string | null; limit: number }[] = [];
const indexOnly: SearchAdapter = {
	extraKeys: ["box"],
	async index(query, { cursor, limit, container }) {
		seen.push({ query, container, limit });
		let rest = newestFirst.filter((i) => matches(query, i) && (!container || i.container === container));
		if (cursor) {
			const [date, id] = decodeCursor(cursor, ["number", "number"]);
			rest = rest.filter((i) => i.date < date || (i.date === date && Number(i.id) < id));
		}
		const page = rest.slice(0, limit);
		const last = page.at(-1);
		return { items: page, next: rest.length > limit && last ? encodeCursor([last.date, Number(last.id)]) : null };
	},
};
const withUpstream: SearchAdapter = {
	...indexOnly,
	async upstream(query, { limit }) {
		const old = (id: string, date: number) => ({ ...items[0], id, date });
		return [old("u1", 10), old("u2", 30), old("u1", 10), old("u3", 20)].slice(0, limit);
	},
};

function app(adapter: SearchAdapter) {
	const a = new Hono();
	a.get("/search", searchRoute(adapter));
	a.onError(jsonErrorHandler());
	return a;
}
const get = async (adapter: SearchAdapter, qs: string) => {
	const res = await app(adapter).request(`/search?${qs}`);
	return { status: res.status, data: (await res.json()) as any };
};

describe("search route", () => {
	it("pages newest first, append-only: no gaps, no repeats, even with equal dates", async () => {
		const got: string[] = [];
		let cursor: string | null = null;
		let pages = 0;
		do {
			const { status, data } = await get(indexOnly, `q=cafe&limit=10${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`);
			expect(status).toBe(200);
			expect(data.q).toBe("cafe");
			expect(data.tier).toBe("index");
			got.push(...data.items.map((i: CocoItem) => i.id));
			cursor = data.next;
			pages++;
		} while (cursor && pages < 20);
		const expected = newestFirst.filter((i) => i.title.startsWith("Café")).map((i) => i.id);
		expect(got).toEqual(expected);
		expect(pages).toBe(Math.ceil(expected.length / 10));
	});

	it("folds the query and passes the app's extra keys, the container and the limit", async () => {
		seen.length = 0;
		const { data } = await get(indexOnly, `q=${encodeURIComponent("علی box:1 is:unread")}&container=1&limit=5`);
		expect(seen[0]).toEqual({ query: parse("علی box:1 is:unread", ["box"]), container: "1", limit: 5 });
		expect(data.items.map((i: CocoItem) => i.id)).toEqual(newestFirst.filter((i) => i.title === "علي" && i.unread && i.container === "1").slice(0, 5).map((i) => i.id));
		expect(data.q).toBe("علی box:1 is:unread");
	});

	it("an empty query answers nothing without asking the adapter", async () => {
		seen.length = 0;
		for (const qs of ["", "q=", "q=%20%20", "q=&tier=upstream"]) {
			const { status, data } = await get(withUpstream, qs);
			expect(status).toBe(200);
			expect(data).toEqual({ q: data.q, tier: qs.includes("upstream") ? "upstream" : "index", items: [], next: null });
		}
		expect(seen).toHaveLength(0);
	});

	it("a container alone lists it, newest first, page after page, and asks the provider too", async () => {
		const { data } = await get(indexOnly, "q=&container=1&limit=100");
		const inContainer = newestFirst.filter((i) => i.container === "1").map((i) => i.id);
		expect(inContainer.length).toBeGreaterThan(0);
		expect(data.items.map((i: CocoItem) => i.id)).toEqual(inContainer);
		expect((await get(withUpstream, "container=1&tier=upstream")).data.items.map((i: CocoItem) => i.id)).toEqual(["u2", "u3", "u1"]);
	});

	it("tier=upstream: merged newest first, repeats dropped, no cursor; none without an upstream", async () => {
		const { data } = await get(withUpstream, "q=x&tier=upstream");
		expect(data.tier).toBe("upstream");
		expect(data.items.map((i: CocoItem) => i.id)).toEqual(["u2", "u3", "u1"]);
		expect(data.next).toBeNull();
		expect((await get(indexOnly, "q=x&tier=upstream")).data).toEqual({ q: "x", tier: "upstream", items: [], next: null });
	});

	it("bad input is a 400 { error }", async () => {
		for (const qs of [
			"q=x&tier=device",
			"q=x&tier=agent",
			"q=x&tz=Mars/Base",
			"q=x&limit=0",
			"q=x&limit=101",
			"q=x&limit=abc",
			"q=x&limit=2.5",
			"q=x&cursor=nope",
			`q=x&cursor=${encodeCursor(["a", 1])}`,
			`q=x&tier=upstream&cursor=${encodeCursor([1, 1])}`,
			`q=${"x".repeat(1001)}`,
			`q=x&container=${"c".repeat(201)}`,
		]) {
			const { status, data } = await get(withUpstream, qs);
			expect(status, qs).toBe(400);
			expect(Object.keys(data)).toEqual(["error"]);
		}
	});

	it("cursors round-trip", () => {
		expect(decodeCursor(encodeCursor([5, "a:b~c", 0]), ["number", "string", "number"])).toEqual([5, "a:b~c", 0]);
	});
});
