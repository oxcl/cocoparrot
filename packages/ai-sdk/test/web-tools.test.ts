import { describe, expect, it } from "vitest";
import { webTools } from "../src";

const ai = (searches: boolean) =>
	({
		searches: async () => searches,
		search: async ({ query }: { query: string }) => ({ results: query === "none" ? [] : [{ title: "A", url: "https://a.example/", text: query }] }),
		read: async ({ url }: { url: string }) => (url.includes("gone") ? { error: "page_gone", status: 410 } : { url, title: "A", text: "x".repeat(30), truncated: false }),
	}) as never;
const signal = new AbortController().signal;

describe("webTools", () => {
	it("offers search only where somebody searches", async () => {
		expect((await webTools({ ai: ai(true), userId: 1 })).map((t) => t.name)).toEqual(["search_web", "read_page"]);
		expect((await webTools({ ai: ai(false), userId: 1 })).map((t) => t.name)).toEqual(["read_page"]);
	});

	it("answers in words a model can go on with", async () => {
		const [search, read] = await webTools({ ai: ai(true), userId: 1, pageChars: 10 });
		expect(search.parse({ query: " " }).ok).toBe(false);
		expect(await search.run("none", signal)).toContain("Nothing was found");
		expect(JSON.parse(await search.run("jobs", signal))).toEqual([{ title: "A", url: "https://a.example/", text: "jobs" }]);
		expect(read.parse({ url: "a.example" }).ok).toBe(false);
		expect(JSON.parse(await read.run("https://a.example/", signal))).toEqual({ url: "https://a.example/", title: "A", text: "x".repeat(10), truncated: true });
		expect(await read.run("https://a.example/gone", signal)).toContain("gone");
	});
});
