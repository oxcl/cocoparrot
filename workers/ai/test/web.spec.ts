import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { publicUrl, readPage } from "../src/page";
import { read, search, searchOf } from "../src/web";

let sites: Record<string, () => Response>;
let calls: { url: string; init: RequestInit }[];
let errorSpy: ReturnType<typeof vi.spyOn>;
beforeEach(() => {
	[sites, calls] = [{}, []];
	errorSpy = vi.spyOn(console, "error").mockImplementation(() => {});
	vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
		calls.push({ url, init });
		const site = sites[url.split("?")[0]];
		if (!site) throw new TypeError("no connection");
		return site();
	});
});
afterEach(() => {
	vi.unstubAllGlobals();
	vi.restoreAllMocks();
});

const html = (body: string, status = 200) => () => new Response(body, { status, headers: { "content-type": "text/html; charset=utf-8" } });
const LONG = "We build things that people like to use every day. ".repeat(20).trim();
const exa = { SEARCH_URL: "exa", SEARCH_KEY: "k" };
const tinyfish = { SEARCH_URL: "tinyfish", SEARCH_KEY: "k" };
const URL1 = "https://jobs.example/1";
const get = { userId: 1, url: URL1 };

describe("search", () => {
	it("is done by whom the person chose, else by ChatGPT where that answers", () => {
		expect([{}, { AI_URL: "cloudflare" }, { AI_URL: "https://ai.example/v1" }, { AI_URL: "chatgpt" }, { AI_URL: "chatgpt", SEARCH_URL: "off" }, exa, tinyfish].map(searchOf)).toEqual(["off", "off", "off", "chatgpt", "off", "exa", "tinyfish"]);
	});

	it("Exa", async () => {
		sites["https://api.exa.ai/search"] = () => Response.json({ results: [{ title: "A", url: "https://a.example/", highlights: ["one", "two"], publishedDate: "2026-12-01" }, { title: null, url: "https://b.example/" }, { url: "nonsense" }] });
		expect(await search(exa, { userId: 1, query: " remote jobs ", max: 50 })).toEqual({ results: [{ title: "A", url: "https://a.example/", text: "one … two", publishedAt: "2026-12-01" }, { title: "b.example", url: "https://b.example/", text: "" }] });
		expect(new Headers(calls[0].init.headers).get("x-api-key")).toBe("k");
		expect(JSON.parse(calls[0].init.body as string)).toMatchObject({ query: "remote jobs", numResults: 10 });
	});

	it("TinyFish", async () => {
		sites["https://api.search.tinyfish.ai/"] = () => Response.json({ results: [1, 2, 3].map((n) => ({ title: `T${n}`, url: `https://a.example/${n}`, snippet: "s" })) });
		expect(await search(tinyfish, { userId: 1, query: "a&b", max: 2 })).toEqual({ results: [1, 2].map((n) => ({ title: `T${n}`, url: `https://a.example/${n}`, text: "s" })) });
		expect(new URL(calls[0].url).searchParams.get("query")).toBe("a&b");
	});

	it("tells a wrong key, and a used-up one, and logs neither key nor query", async () => {
		sites["https://api.exa.ai/search"] = () => new Response("no", { status: 401 });
		expect(await search(exa, { userId: 1, query: "secret words" })).toMatchObject({ error: "ai_unavailable", message: expect.stringContaining("Coco Cloud") });
		sites["https://api.exa.ai/search"] = () => new Response("no", { status: 402 });
		expect(await search(exa, { userId: 1, query: "secret words" })).toMatchObject({ error: "ai_used_up", status: 429 });
		expect(errorSpy.mock.calls).toEqual([["llm provider failed", "exa search", "key"], ["llm provider failed", "exa search", "limit"]]);
		for (const query of ["", "x".repeat(1001)]) expect(await search(exa, { userId: 1, query })).toMatchObject({ status: 400 });
	});
});

describe("read", () => {
	it("fetches the page itself, follows it, and asks nobody when that is enough", async () => {
		sites[URL1] = () => new Response(null, { status: 302, headers: { location: "/jobs/1" } });
		sites["https://jobs.example/jobs/1"] = html(`<title>A &amp; B</title><p>${LONG}</p>`);
		expect(await read(exa, get)).toEqual({ url: "https://jobs.example/jobs/1", title: "A & B", text: LONG, truncated: false });
		expect(calls.length).toBe(2);
	});

	it("tells a page that is gone from one that can't be read", async () => {
		sites[URL1] = html("Not here", 404);
		expect(await read({}, get)).toMatchObject({ error: "page_gone", status: 410 });
		sites[URL1] = html("Go away", 403);
		expect(await read({}, get)).toMatchObject({ error: "page_unreadable", status: 422 });
		delete sites[URL1];
		expect(await read({}, get)).toMatchObject({ error: "page_unreadable" });
	});

	it("gives a page that needs a browser to who searches", async () => {
		sites[URL1] = html("<div id=root></div><p>Turn on JavaScript</p>");
		sites["https://api.exa.ai/contents"] = () => Response.json({ results: [{ url: URL1, title: "Job", text: LONG }], statuses: [{ id: URL1, status: "success" }] });
		expect(await read(exa, get)).toMatchObject({ title: "Job", text: LONG });
		sites["https://api.fetch.tinyfish.ai"] = () => Response.json({ results: [], errors: [{ url: URL1, error: "page_not_found", status: 404 }] });
		expect(await read(tinyfish, get)).toMatchObject({ error: "page_gone" });
		// Nobody can do better: what little there is may say it all ("no longer open").
		sites["https://api.fetch.tinyfish.ai"] = () => Response.json({ results: [], errors: [{ url: URL1, error: "bot_blocked" }] });
		expect(await read(tinyfish, get)).toMatchObject({ text: "Turn on JavaScript" });
		sites[URL1] = html("", 403);
		sites["https://api.fetch.tinyfish.ai"] = () => new Response("", { status: 429 });
		expect(await read(tinyfish, get)).toMatchObject({ error: "ai_used_up" });
	});

	it("never fetches what isn't on the public internet, also not after a redirect", async () => {
		for (const url of ["http://127.0.0.1/", "http://2130706433/", "http://0x7f.1/", "http://[::1]/", "http://localhost/", "http://router/", "http://a.internal/", "http://a.internal./", "https://a.example:8443/", "https://me:pw@a.example/", "file:///etc/passwd", "nonsense", 7])
			expect(publicUrl(url), String(url)).toBeNull();
		expect(publicUrl("https://a.example/x#y")).toBe("https://a.example/x");
		sites[URL1] = () => new Response(null, { status: 302, headers: { location: "http://169.254.169.254/latest" } });
		expect(await read({}, get)).toMatchObject({ error: "page_unreadable" });
		expect(calls.map((c) => c.url)).toEqual([URL1]);
	});

	it("takes the words of a page, and the posting it only tells search engines", async () => {
		const page = `<!doctype html><head><title>Job</title><style>p{}</style><script>var a="<p>no</p>"</script>
			<script type="application/ld+json">{"@context":"https://schema.org","@type":"JobPosting","title":"Engineer","hiringOrganization":{"name":"Acme"},"validThrough":"2027-01-01","description":"&lt;p&gt;Write &amp;amp; test code for people who use it all day.&lt;/p&gt;&lt;ul&gt;&lt;li&gt;Go&lt;/li&gt;&lt;/ul&gt;"}</script></head>
			<body><svg><title>icon</title></svg><h1>Hello   <b>you</b></h1><ul><li>One<li>Two</ul>a<br>b</body>`;
		const { title, text } = await readPage(page);
		expect(title).toBe("Job");
		expect(text).toMatch(/^Hello you\n+One\n+Two\n+a\nb\n\n\{"title":"Engineer","company":"Acme"/);
		expect(text).toMatch(/Write & test code for people who use it all day\.\n+Go$/);
		expect(text).not.toMatch(/icon|var a|<p>/);
	});
});
