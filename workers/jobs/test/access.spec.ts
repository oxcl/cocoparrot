import { env, SELF } from "cloudflare:test";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";
import { ROUTES } from "../src/api";
import { RIGHTS, type Right } from "../src/caller";
import { agent, ALICE, BASE, call, MALLORY, ok, OWNER, ROBOT, run, signIn, uuid } from "./helpers";

const path = (p: string) => p.replace(":id", uuid());

describe("who may call", () => {
	it("refuses, on every endpoint, everyone but the owner and the agents", async () => {
		const strangers = [
			["the owner's own API key", fakeApiKey(OWNER)],
			["a member with the app", signIn(ALICE)],
			["a member's API key", fakeApiKey(ALICE)],
			["an agent nobody made here", fakeApiKey(ROBOT)],
			["a member without the app", signIn(MALLORY)],
		];
		for (const r of ROUTES) {
			for (const [who, token] of strangers) {
				const a = await call(token, r.method, path(r.path), r.method === "GET" || r.method === "DELETE" ? undefined : {});
				expect(a.status, `${who}: ${r.method} ${r.path}`).toBe(403);
			}
			expect((await SELF.fetch(`${BASE}/api${path(r.path)}`, { method: r.method })).status).toBe(401);
		}
	});

	it("refuses the owner's session of another app", async () => {
		expect((await call(`test-token-${OWNER}.x@mail`, "GET", "/me")).status).toBe(401);
	});

	it("lets the owner in with the web's cookies, but no other site use them", async () => {
		const headers = { cookie: `coco_at=${signIn()}`, "content-type": "application/json" };
		expect((await SELF.fetch(`${BASE}/api/me`, { headers })).status).toBe(200);
		const body = JSON.stringify({ visa: "x" });
		const from = (origin: string) => SELF.fetch(`${BASE}/api/profile/basics`, { method: "PUT", headers: { ...headers, origin }, body });
		expect((await from("https://evil.test")).status).toBe(403);
		expect((await from(BASE)).status).toBe(200);
	});

	it("answers who is signed in", async () => {
		const before = (await ok(signIn(), "GET", "/me")).agents;
		await agent();
		expect(await ok(signIn(), "GET", "/me")).toEqual({ user: { id: OWNER, username: "owner" }, agents: before + 1, assisted: true, ai: true, files: true });
	});
});

describe("rights", () => {
	it("lets a key do what its rights allow, on every endpoint, and nothing else", async () => {
		const included: Partial<Record<Right, Right[]>> = { manage: ["manage", "search"] };
		for (const right of RIGHTS) {
			const { key } = await agent([right]);
			const has = included[right] ?? [right];
			for (const r of ROUTES) {
				const may = r.access === "any" || (r.access !== "owner" && r.access.some((x) => has.includes(x)));
				const a = await call(key, r.method, path(r.path), r.method === "GET" || r.method === "DELETE" ? undefined : {});
				if (may) expect(a.status, `${right}: ${r.method} ${r.path}`).not.toBe(403);
				else expect(a.status, `${right}: ${r.method} ${r.path}`).toBe(403);
			}
		}
	});

	it("keeps what only the owner may do from an agent with every right", async () => {
		const { key } = await agent();
		const ownerOnly = ["PUT /profile/material/:id", "DELETE /profile/material/:id", "POST /profile/entries/:id/documents", "GET /profile/documents/:id", "DELETE /profile/documents/:id", "GET /profile/photo", "PUT /profile/photo", "DELETE /profile/photo"];
		ownerOnly.push("POST /activity/:id/undo", "GET /me", "GET /connect", "GET /website-hook", "PUT /website-hook", "POST /website-hook/send", "GET /settings", "PUT /settings", "GET /agents", "POST /agents", "PUT /agents/:id", "DELETE /agents/:id");
		ownerOnly.push("POST /jobs/:id/submitted", "POST /jobs/move", "POST /jobs/delete", "POST /jobs/:id/people", "PUT /people/:id", "DELETE /people/:id", "GET /jobs/:id/cv.pdf", "GET /resumes/:id/cv.pdf", "GET /today", "GET /reminders", "GET /chat", "POST /chat");
		for (const action of ["rewrite", "write", "accept", "drop", "answer", "dismiss", "done", "later", "retry", "decline"]) ownerOnly.push(`POST /today/:id/${action}`);
		ownerOnly.push("GET /devices", "POST /devices", "DELETE /devices/:id", "GET /push/socket", "POST /test-push");
		expect(ROUTES.filter((r) => r.access === "owner").map((r) => `${r.method} ${r.path}`).sort()).toEqual([...ownerOnly].sort());
		for (const line of ownerOnly) {
			const [method, p] = line.split(" ");
			expect(await call(key, method, path(p), method === "POST" || method === "PUT" ? {} : undefined), line).toEqual({ status: 403, data: { error: "Only the owner can do this." } });
		}
	});
});

describe("agents", () => {
	it("are made with a key that is shown once, and one Coco Auth user each", async () => {
		const owner = signIn();
		const r = await call(owner, "POST", "/agents", { name: " Scout  ", rights: ["manage", "search", "search"] });
		expect(r.status).toBe(201);
		expect(r.data.agent).toMatchObject({ name: "Scout", rights: ["search", "manage"], lastSeenAt: null, revokedAt: null });
		expect((await ok(r.data.key, "GET", "/search")).avoid).toEqual([]);
		const listed = await ok(owner, "GET", "/agents");
		expect(JSON.stringify(listed)).not.toContain(r.data.key);
		const mine = listed.agents.find((a: { id: string }) => a.id === r.data.agent.id);
		expect(mine.lastSeenAt).toBeGreaterThan(Date.now() - 60_000);
		const { auth_user_id } = (await env.DB.prepare("SELECT auth_user_id FROM jobs_agents WHERE id = ?").bind(mine.id).first<{ auth_user_id: number }>())!;
		const [user] = await env.AUTH.getUsers([auth_user_id]);
		expect(user).toMatchObject({ kind: "agent", apps: ["jobs"] });
		expect(user.username).toMatch(/^jobs-agent-scout-[0-9a-f]{8}$/);
	});

	it("need a name of their own and at least one right that exists", async () => {
		const owner = signIn();
		const { name, id } = await agent();
		const make = (body: object) => call(owner, "POST", "/agents", body);
		expect((await make({ name: name.toUpperCase(), rights: ["search"] })).status).toBe(409);
		for (const taken of ["owner", "System"]) expect((await make({ name: taken, rights: ["search"] })).status).toBe(400);
		expect((await make({ name: "x", rights: [] })).status).toBe(400);
		expect((await make({ name: "x", rights: ["admin"] })).data.error).toContain("must be one of: search, work, manage");
		expect((await make({ rights: ["search"] })).data.error).toBe("name is missing");
		await ok(owner, "DELETE", `/agents/${id}`);
		expect((await make({ name, rights: ["search"] })).status).toBe(201);
	});

	it("change rights at once", async () => {
		const owner = signIn();
		const a = await agent(["work"]);
		const b = await agent(["work"]);
		expect((await call(a.key, "GET", "/activity")).status).toBe(403);
		expect((await ok(owner, "PUT", `/agents/${a.id}`, { rights: ["manage"] })).rights).toEqual(["manage"]);
		expect((await call(a.key, "GET", "/activity")).status).toBe(200);
		expect((await call(owner, "PUT", `/agents/${a.id}`, { name: b.name })).status).toBe(409);
		expect((await call(owner, "PUT", `/agents/${uuid()}`, { rights: ["search"] })).status).toBe(404);
	});

	it("are locked out once revoked, and stay listed", async () => {
		const owner = signIn();
		const a = await agent();
		await ok(owner, "DELETE", `/agents/${a.id}`);
		expect((await call(a.key, "GET", "/search")).status).toBe(401);
		const listed = (await ok(owner, "GET", "/agents")).agents.find((x: { id: string }) => x.id === a.id);
		expect(listed.revokedAt).toBeGreaterThan(0);
		expect((await call(owner, "DELETE", `/agents/${a.id}`)).status).toBe(409);
		expect((await call(owner, "PUT", `/agents/${a.id}`, { rights: ["search"] })).status).toBe(409);
	});

	it("are locked out by the row alone, even if the key still lived", async () => {
		const a = await agent();
		await env.DB.prepare("UPDATE jobs_agents SET revoked_at = 1 WHERE id = ?").bind(a.id).run();
		expect((await call(a.key, "GET", "/search")).status).toBe(403);
	});

	it("aren't quiet any more when seen again", async () => {
		const a = await agent();
		await env.DB.prepare("UPDATE jobs_agents SET last_seen_at = 5, quiet_since = 6 WHERE id = ?").bind(a.id).run();
		await ok(a.key, "GET", "/search");
		const row = await env.DB.prepare("SELECT last_seen_at, quiet_since FROM jobs_agents WHERE id = ?").bind(a.id).first<{ last_seen_at: number; quiet_since: null }>();
		expect(row!.quiet_since).toBeNull();
		expect(row!.last_seen_at).toBeGreaterThan(6);
	});

	it("have a history the owner sees, which can't be undone", async () => {
		const a = await agent(["work"]);
		const { activity } = await ok(signIn(), "GET", "/activity");
		expect(activity[0]).toMatchObject({ action: "agent.add", actor: "owner", summary: `Made the agent ${a.name}`, canUndo: false });
		expect((await call(signIn(), "POST", `/activity/${activity[0].id}/undo`)).status).toBe(409);
	});
});

describe("runs", () => {
	it("a write belongs to the agent's own open run, or to none", async () => {
		const [a, b] = [await agent(), await agent()];
		const add = (runId: string) => call(a.key, "POST", "/profile/material", { entryId: null, text: uuid(), runId });
		const mine = await run(a.id);
		expect((await add(mine)).status).toBe(201);
		const { activity } = await ok(signIn(), "GET", `/activity?run=${mine}`);
		expect(activity).toHaveLength(1);
		expect(activity[0]).toMatchObject({ runId: mine, actor: a.name, action: "material.add" });
		for (const other of [await run(b.id), await run(a.id, true), uuid()]) expect((await add(other)).status).toBe(400);
		expect((await call(signIn(), "PUT", "/search", { runId: mine })).data.error).toBe("runId is only for agents");
	});

	it("a delete names its run in the address", async () => {
		const a = await agent();
		const mine = await run(a.id);
		const e = await ok(a.key, "POST", "/profile/entries", { type: "writing", onCv: true, data: { title: "Post" } });
		expect((await call(a.key, "DELETE", `/profile/entries/${e.id}?runId=${uuid()}`)).status).toBe(400);
		await ok(a.key, "DELETE", `/profile/entries/${e.id}?runId=${mine}`);
		expect((await ok(signIn(), "GET", `/activity?run=${mine}`)).activity[0].action).toBe("entry.delete");
	});
});
