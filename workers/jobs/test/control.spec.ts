import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { commit, Conflict, must } from "../src/db";
import type { AppEnv } from "../src/lib";
import { searchSentence } from "../src/searches";
import { agent, BASE, call, lastActivity, material, ok, signIn, uuid } from "./helpers";

const t = signIn();

describe("search and settings", () => {
	it("start empty, with the pay a visa asks for as a hint to the owner", async () => {
		const { payHints, ...s } = await ok(t, "GET", "/search");
		expect(s).toEqual({ searches: [], sources: [], companies: [], avoid: [] });
		expect(payHints.map((h: { country: string }) => h.country)).toEqual(["Germany", "Netherlands"]);
		expect(await ok(t, "GET", "/settings")).toEqual({ websiteUrl: "", mailDomain: "", guideText: "", cocoWorks: false });
	});

	it("a search is added, changed, switched off and deleted on its own", async () => {
		const id = uuid();
		const made = await call(t, "POST", "/searches", { id, kinds: ["IT", " ", "IT"], countries: ["Germany"], pay: { amount: 48_108.6, currency: "EUR", per: "year" } });
		const s = { id, title: "", kinds: ["IT"], workplace: "any", countries: ["Germany"], pay: { amount: 48_108.6, currency: "EUR", per: "year" }, languages: [], sponsor: false, note: "", enabled: true };
		expect(made).toEqual({ status: 201, data: s });
		expect(await lastActivity()).toMatchObject({ action: "search.add", summary: "Added the search IT jobs in Germany" });
		expect((await call(t, "POST", "/searches", { id, kinds: ["Again"] })).data).toEqual(s);
		const other = await ok(t, "POST", "/searches", { workplace: "remote" });
		expect(await lastActivity()).toMatchObject({ summary: "Added the search Any remote jobs anywhere in the world" });
		expect(await ok(t, "PUT", `/searches/${id}`, { enabled: false })).toEqual({ ...s, enabled: false });
		expect(await lastActivity()).toMatchObject({ summary: "Switched off the search IT jobs in Germany" });
		expect(await ok(t, "PUT", `/searches/${id}`, { pay: null, sponsor: true })).toEqual({ ...s, enabled: false, pay: null, sponsor: true });
		await ok(t, "DELETE", `/searches/${id}`);
		expect((await call(t, "PUT", `/searches/${id}`, { enabled: true })).status).toBe(404);
		expect((await ok(t, "GET", "/search")).searches).toEqual([other]);
		await ok(t, "DELETE", `/searches/${other.id}`);
	});

	it("says what is wrong with a search", async () => {
		const wrong = async (body: object) => (await call(t, "POST", "/searches", body)).data.error;
		expect(await wrong({ kinds: "IT" })).toBe("kinds must be a list");
		expect(await wrong({ workplace: "home" })).toBe("workplace must be one of: any, remote, on_site");
		expect(await wrong({ pay: { amount: 0, currency: "EUR", per: "year" } })).toContain("pay.amount must be a number from 1");
		expect(await wrong({ sponsor: "yes" })).toBe("sponsor must be true or false");
		expect(await wrong({ roles: [] })).toContain("roles");
	});

	it("titles read like a sentence", () => {
		const title = (kinds: string[], workplace: "any" | "remote" | "on_site", countries: string[]) => searchSentence({ kinds, workplace, countries });
		expect(title(["IT"], "remote", [])).toBe("Remote IT jobs anywhere in the world");
		expect(title(["Anything that fits my profile"], "any", ["Germany"])).toBe("Jobs that fit my profile in Germany");
		expect(title(["IT", "Anything that fits my profile"], "remote", [])).toBe("Remote IT jobs and others that fit my profile anywhere in the world");
		expect(title([], "any", ["Germany", "Netherlands"])).toBe("Any jobs in Germany or the Netherlands");
		expect(title(["Data", "DevOps", "IT"], "on_site", ["United Kingdom"])).toBe("On-site Data, DevOps or IT jobs in the United Kingdom");
	});

	it("are called as the owner says, and agents still read what they look for", async () => {
		const s = await ok(t, "POST", "/searches", { title: " Dream\n job ", kinds: ["Cartography"], countries: ["Sweden"] });
		expect(s.title).toBe("Dream job");
		expect((await lastActivity()).summary).toBe("Added the search Dream job");
		const guide = await ok((await agent(["search"])).key, "GET", "/guide");
		expect(guide).toMatch(/### \d+\. Dream job\n\n- Cartography jobs in Sweden\n/);
		expect((await call(t, "PUT", `/searches/${s.id}`, { title: "x".repeat(101) })).status).toBe(400);
		expect((await ok(t, "PUT", `/searches/${s.id}`, { title: "" })).title).toBe("");
		expect((await lastActivity()).summary).toBe("Changed the search Cartography jobs in Sweden");
		await ok(t, "DELETE", `/searches/${s.id}`);
	});

	it("keep the lists that aren't sent; every agent reads the search and one with manage changes it", async () => {
		await ok(t, "PUT", "/search", { companies: ["Kartenwerk", " ", "Kartenwerk"] });
		const manager = await agent(["manage"]);
		const s = await ok(manager.key, "PUT", "/search", { avoid: ["Ads"] });
		expect(s).toMatchObject({ companies: ["Kartenwerk"], avoid: ["Ads"] });
		expect(await lastActivity()).toMatchObject({ actor: manager.name, action: "searchLists.edit", before: { avoid: [] }, after: { avoid: ["Ads"] } });
		const mine = await ok(manager.key, "POST", "/searches", { kinds: ["IT"] });
		const { key } = await agent(["search"]);
		expect(await ok(key, "GET", "/search")).toEqual({ ...s, searches: [mine] });
		for (const [method, path] of [["PUT", "/search"], ["POST", "/searches"], ["PUT", `/searches/${mine.id}`], ["DELETE", `/searches/${mine.id}`]] as const) {
			expect((await call(key, method, path, method === "DELETE" ? undefined : {})).data.error).toBe("This key may not do this: it needs the right manage.");
		}
		await ok(manager.key, "DELETE", `/searches/${mine.id}`);
		expect((await call(t, "PUT", "/search", { avoid: "Ads" })).data.error).toBe("avoid must be a list");
	});

	it("the website is a web address or nothing", async () => {
		expect(await ok(t, "PUT", "/settings", { websiteUrl: "https://example.com" })).toEqual({ websiteUrl: "https://example.com", mailDomain: "", guideText: "", cocoWorks: false });
		expect((await call(t, "PUT", "/settings", { websiteUrl: "example.com" })).status).toBe(400);
		expect((await ok(t, "PUT", "/settings", { websiteUrl: "" })).websiteUrl).toBe("");
	});
});

describe("activity", () => {
	it("comes newest first, in pages that don't overlap", async () => {
		for (let i = 0; i < 53; i++) await material(null);
		const first = await ok(t, "GET", "/activity");
		expect(first.activity).toHaveLength(50);
		const second = await ok(t, "GET", `/activity?before=${first.next}`);
		const all = [...first.activity, ...second.activity].map((a: { id: number }) => a.id);
		expect(all).toEqual([...all].sort((a, b) => b - a));
		expect(new Set(all).size).toBe(all.length);
		let next = second.next;
		while (next !== null) ({ next } = await ok(t, "GET", `/activity?before=${next}`));
	});

	it("can be narrowed to a kind, a job or a run", async () => {
		const job = uuid();
		const add = (kind: string, jobId: string | null) =>
			env.DB.prepare("INSERT INTO jobs_activity (at, actor, action, kind, target_type, target_id, job_id, summary) VALUES (1, 'system', 'job.x', ?, 'job', 'x', ?, 's')").bind(kind, jobId).run();
		for (const kind of ["run", "found", "skipped", "email", "error"]) await add(kind, job);
		for (const [filter, kind] of Object.entries({ runs: "run", found: "found", skipped: "skipped", emails: "email", errors: "error" })) {
			const { activity } = await ok(t, "GET", `/activity?filter=${filter}`);
			expect(activity).toHaveLength(1);
			expect(activity[0]).toMatchObject({ kind, jobId: job, canUndo: false, before: null });
		}
		expect((await ok(t, "GET", `/activity?job=${job}`)).activity).toHaveLength(5);
		for (const bad of ["filter=constructor", "before=x", "job=x", "run=x"]) expect((await call(t, "GET", `/activity?${bad}`)).status, bad).toBe(400);
	});
});

describe("a batch", () => {
	it("writes nothing at all when one of its conditions doesn't hold", async () => {
		const e = env as unknown as AppEnv;
		const change = (name: string) => env.DB.prepare("UPDATE jobs_basics SET visa = ?").bind(name);
		const visa = () => env.DB.prepare("SELECT visa FROM jobs_basics").first("visa");
		await commit(e, [change("one"), must(e, "changes() = 1"), must(e, "1")]);
		await expect(commit(e, [change("two"), must(e, "0")])).rejects.toBeInstanceOf(Conflict);
		await expect(commit(e, [change("two"), env.DB.prepare("SELECT nonsense")])).rejects.not.toBeInstanceOf(Conflict);
		expect(await visa()).toBe("one");
	});
});

describe("the worker", () => {
	it("answers health and nothing it doesn't know", async () => {
		expect(await (await SELF.fetch(`${BASE}/health`)).json()).toMatchObject({ status: "ok" });
		expect(await call(t, "GET", "/nothing")).toEqual({ status: 404, data: { error: "Not found" } });
		const r = await SELF.fetch(`${BASE}/api/profile/entries`, { method: "POST", headers: { authorization: `Bearer ${t}` }, body: "[]" });
		expect(await r.json()).toEqual({ error: "Expected a JSON object" });
	});
});
