import { describe, expect, it } from "vitest";
import { ROUTES } from "../src/api";
import { RIGHTS, type Right } from "../src/caller";
import { mayCall } from "../src/router";
import { KINDS, WORK_KINDS } from "../src/work/claims";
import { agent, call, entry, job, JOB, material, ok, signIn, unique, workFor } from "./helpers";

const t = signIn();
const guide = (token: string) => ok<string>(token, "GET", "/guide");

describe("the guide", () => {
	it("names exactly the endpoints, rights and work of each key", async () => {
		for (const right of RIGHTS) {
			const { key } = await agent([right]);
			const text = await guide(key);
			const rights = new Set<Right>(right === "manage" ? ["manage", "jobs", "material"] : [right]);
			for (const r of ROUTES) {
				const may = r.access !== "owner" && mayCall({ kind: "agent", id: "", name: "", rights }, r.access);
				expect(text.includes(`- \`${r.method} ${r.path}\``), `${right}: ${r.method} ${r.path}`).toBe(may);
			}
			for (const x of RIGHTS) expect(text.includes(`- \`${x}\`: `), `${right}: ${x}`).toBe(rights.has(x));
			for (const kind of WORK_KINDS) expect(text.includes(`(\`${kind}\`)`)).toBe(rights.has(kind));
		}
	});

	it("says what a body may have, and never what only the owner sends", async () => {
		const text = await guide((await agent()).key);
		expect(text).toContain("Body: { entryId, text, source, runId? }");
		expect(text).toContain("Body: { key, purpose }");
		expect(text).not.toMatch(/Body: \{ [^}]*\b(id|how|intros)\b/);
		expect(text).toContain("https://jobs.test/api");
		for (const rule of KINDS.judge.rules) expect(text).toContain(rule);
	});

	it("comes whole in the briefing of a new agent, with its key and for its rights", async () => {
		const name = `Scout ${unique()}`;
		const { key, briefing } = await ok(t, "POST", "/agents", { name, rights: ["jobs"] });
		for (const said of ["- Address: https://jobs.test/api\n", `- Your name there: ${name}\n`, `- Your key: ${key}\n`, `curl -H "Authorization: Bearer ${key}" https://jobs.test/api/guide`]) expect(briefing).toContain(said);
		expect(briefing.endsWith(await guide(key))).toBe(true);
		expect(briefing).not.toContain("`judge`: ");
		expect(await guide(key)).not.toContain(key);
	});

	it("says how to get past Cloudflare, which refuses some libraries by their name", async () => {
		const text = await guide((await agent(["jobs"])).key);
		for (const said of ["`User-Agent: CocoJobsAgent/1.0`", "error code: 1010"]) expect(text).toContain(said);
	});

	it("shows results that are taken as they are", async () => {
		const { key } = await agent();
		const text = await guide(key);
		const examples = [...text.matchAll(/```json\n([\s\S]*?)\n```/g)].map((m) => JSON.parse(m[1]));
		expect(examples).toHaveLength(WORK_KINDS.length);
		const j = await job();
		for (const [i, kind] of (["judge", "research"] as const).entries()) {
			const { id } = await workFor(kind, j.id);
			const { claim } = await ok(key, "POST", `/work/${id}/claim`);
			await ok(key, "POST", `/work/${id}/complete`, { ...examples[i], claim });
		}
	});

	it("has the searches that are on and the owner's words, and nothing of the profile", async () => {
		const secret = `Geheim${unique()}`;
		for (const onCv of [false, true]) {
			const e = await entry({ onCv, data: { ...JOB, organization: secret, reference: secret } });
			await material(e.id, secret);
		}
		expect(await guide((await agent()).key)).toContain("no search switched on");
		await ok(t, "POST", "/searches", { kinds: ["IT"], countries: ["Germany"], pay: { amount: 48_108.6, currency: "EUR", per: "year" }, note: "Small teams that ship" });
		await ok(t, "POST", "/searches", { kinds: ["Sailing"], enabled: false });
		await ok(t, "POST", "/searches", { kinds: ["Anything that fits my profile"], workplace: "remote" });
		await ok(t, "PUT", "/search", { avoid: ["Ad tech"] });
		await ok(t, "PUT", "/settings", { guideText: "Write short sentences." });
		const text = await guide((await agent()).key);
		for (const said of ["Small teams that ship", "- Ad tech", "Write short sentences.", "### 1. IT jobs in Germany", "### 2. Remote jobs that fit my profile anywhere in the world", "- Any kind of work the owner's profile qualifies them for", "(`GET /profile`)", "- At least €48,108.60 a year"]) expect(text).toContain(said);
		expect(text).not.toContain("Sailing");
		expect(text).not.toContain(secret);
	});

	it("can be read by the owner as an agent, not by one agent as another", async () => {
		const [a, b] = [await agent(["judge"]), await agent(["jobs"])];
		expect(await ok(t, "GET", `/guide?agent=${a.id}`)).toBe(await guide(a.key));
		expect(await guide(t)).toContain("an agent with every right");
		expect((await call(b.key, "GET", `/guide?agent=${a.id}`)).status).toBe(403);
	});
});
