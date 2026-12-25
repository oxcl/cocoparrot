import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";

import { BASE, conv, createAgent, device, json, login, pair, phoneWithLine, signIn, unique, upload, v1 } from "./helpers";


describe("health and web auth", () => {
	it("GET /health returns ok", async () => {
		expect((await SELF.fetch(`${BASE}/health`)).status).toBe(200);
	});

	it("answers with shared JSON errors, security headers and no-store on the API", async () => {
		const res = await SELF.fetch(`${BASE}/api/v1/me`, { headers: { authorization: "Bearer nope" } });
		expect(res.status).toBe(401);
		expect(await res.json()).toEqual({ error: "unauthenticated" });
		expect(res.headers.get("www-authenticate")).toContain("Bearer");
		expect(res.headers.get("cache-control")).toBe("no-store");
		expect(res.headers.get("x-content-type-options")).toBe("nosniff");
		const missing = await SELF.fetch(`${BASE}/api/nothing-here`);
		expect(missing.status).toBe(404);
		expect(await missing.json()).toEqual({ error: "Not found" });
		const key = await pair();
		const bad = await v1(key, "/drafts", { method: "PUT", body: [1, 2] });
		expect(bad).toEqual({ status: 400, data: { error: "Expected a JSON object" } });
	});

	it("redirects to /login when not logged in", async () => {
		const res = await SELF.fetch(`${BASE}/v/inbox`, { redirect: "manual" });
		expect(res.status).toBe(302);
		expect(res.headers.get("location")).toBe("/login");
	});

	it("rejects a wrong password", async () => {
		const res = await SELF.fetch(`${BASE}/login`, {
			method: "POST",
			headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
			body: "username=admin&password=nope",
		});
		expect(res.status).toBe(401);
	});

	it("shows the sidebar after logging in", async () => {
		const cookie = await login();
		const html = await (await SELF.fetch(`${BASE}/v/inbox`, { headers: { cookie } })).text();
		expect(html).toContain("Inbox");
		expect(html).toContain("Phone lines");
		expect(html).toContain("Settings");
	});

	it("blocks cross-site form posts and cookie writes without JSON", async () => {
		const cookie = await login();
		const res = await SELF.fetch(`${BASE}/send`, {
			method: "POST",
			headers: { cookie, origin: "https://evil.example", "content-type": "application/x-www-form-urlencoded" },
			body: "to=1&body=x",
		});
		expect(res.status).toBe(403);
		const api = await SELF.fetch(`${BASE}/api/v1/send`, {
			method: "POST",
			headers: { cookie, "content-type": "text/plain" },
			body: '{"to":"1","body":"x"}',
		});
		expect(api.status).toBe(403);
		expect(await api.json()).toMatchObject({ error: "csrf_rejected" });
	});
});

describe("phones", () => {
	it("rejects unknown tokens and registering without one", async () => {
		expect((await device("bogus", "/me")).status).toBe(401);
		expect((await v1("bogus", "/me")).status).toBe(401);
		const res = await SELF.fetch(`${BASE}/api/device/register`, {
			method: "POST",
			headers: json,
			body: JSON.stringify({ installationId: "a".repeat(16), name: "No token" }),
		});
		expect(res.status).toBe(401);
	});

	it("files messages under the SIM they arrived on", async () => {
		const token = await pair("Dual SIM");
		const r = await device(token, "/lines", {
			method: "POST",
			body: JSON.stringify({ lines: [{ subId: 3, slot: 0, number: "+15550003" }, { subId: 4, slot: 1, carrier: "Work" }] }),
		});
		const { lines } = await r.json<{ lines: { id: number; subId: number }[] }>();
		expect(lines).toHaveLength(2);
		const k = unique();
		await upload(token, [
			{ localId: 1, subId: 3, address: `Bank${k}`, body: "on sim 1", type: 1, date: Date.now(), read: false },
			{ localId: 2, subId: 4, address: `bank${k}`, body: "on sim 2", type: 1, date: Date.now(), read: false },
		]);
		const { data: views } = await v1(token, "/views");
		const lineViews = views.groups.find((g: any) => g.id === "lines").views;
		const sim1 = lineViews.find((v: any) => v.line.id === lines[0].id);
		expect(sim1.name).toBe("+15550003");
		expect(sim1.line.online).toBe(true);
		const { data: one } = await v1(token, `/conversations?view=line:${lines[1].id}`);
		expect(one.items.map((i: any) => i.snippet)).toEqual(["on sim 2"]);
	});

	it("routes sends to the phone that owns the line, with its SIM", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const b = await phoneWithLine("Phone B", 2);
		// Phone A's owner sends through phone B's SIM.
		const sent = await v1(a.token, "/send", { method: "POST", body: { line: b.lineId, to: "+15550001111", body: "via B" } });
		expect(sent.status).toBe(202);

		const claimA = await (await device(a.token, "/outbox")).json<{ items: unknown[] }>();
		expect(claimA.items).toHaveLength(0);
		const claimB = await (await device(b.token, "/outbox")).json<{ items: any[] }>();
		expect(claimB.items).toHaveLength(1);
		expect(claimB.items[0]).toMatchObject({ address: "+15550001111", body: "via B", subId: 2, lineId: b.lineId });
		// Handed out once.
		expect((await (await device(b.token, "/outbox")).json<{ items: unknown[] }>()).items).toHaveLength(0);

		await device(b.token, `/outbox/${claimB.items[0].id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		const status = await v1(a.token, `/outbox/${sent.data.id}`);
		expect(status.data.status).toBe("sent");
	});

	it("turns the phone's SMS line (SIMs not known yet) into its first SIM, keeping its state", async () => {
		const token = await pair("Phone without SIM info");
		const k = unique();
		await upload(token, [{ localId: 1, address: k, body: "before SIMs", type: 1, date: Date.now(), read: false }]);
		const before = (await v1(token, "/conversations?view=inbox")).data;
		const lineId = conv(before, k).lineId;
		await v1(token, `/conversations/${lineId}/${k}/state`, { method: "POST", body: { pinned: true } });
		const r = await device(token, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId: 9, slot: 0 }] }) });
		const { lines } = await r.json<{ lines: { id: number }[] }>();
		expect(lines).toEqual([{ id: lineId, subId: 9 }]);
		expect(conv((await v1(token, "/conversations?view=inbox")).data, k).pinned).toBe(true);
	});

	it("accepts crash reports", async () => {
		const token = await pair();
		expect((await device(token, "/crash", { method: "POST", body: JSON.stringify({ report: "boom" }) })).status).toBe(200);
	});
});

describe("per-user state", () => {
	it("gives each user (and agent) its own unread state, shared by that user's clients", async () => {
		const phone = await phoneWithLine("Owner phone", 1);
		const cookie = await login();
		const k = unique();
		await upload(phone.token, [{ localId: 1, subId: 1, address: k, body: "hi there", type: 1, date: Date.now(), read: false }]);
		const agent = await createAgent(cookie, [{ line: phone.lineId, read: true }]);

		// Unread for both.
		expect(conv((await v1(cookie, "/conversations")).data, k).unread).toBe(1);
		expect(conv((await v1(agent, "/conversations")).data, k).unread).toBe(1);

		// The agent reads it: only the agent's feed changes.
		await v1(agent, `/conversations/${phone.lineId}/${k}/state`, { method: "POST", body: { read: true } });
		expect(conv((await v1(agent, "/conversations")).data, k).unread).toBe(0);
		expect(conv((await v1(cookie, "/conversations")).data, k).unread).toBe(1);

		// The owner reads it on the phone: the owner's web session sees it read too.
		await device(phone.token, "/messages/action", { method: "POST", body: JSON.stringify({ localIds: [1], action: "read" }) });
		expect(conv((await v1(cookie, "/conversations")).data, k).unread).toBe(0);

		// And can mark it unread again from the web, which the phone sees in /changes.
		const since = Date.now() - 1;
		await v1(cookie, `/conversations/${phone.lineId}/${k}/state`, { method: "POST", body: { read: false } });
		expect(conv((await v1(phone.token, "/conversations")).data, k).unread).toBe(1);
		const changes = (await v1(phone.token, `/changes?since=${since}`)).data;
		expect(changes.states.find((s: any) => s.addressKey === k)).toBeTruthy();
	});

	it("starts a new agent's feed at its creation (feed: new)", async () => {
		const phone = await phoneWithLine("P", 1);
		const cookie = await login();
		const k = unique();
		await upload(phone.token, [{ localId: 1, subId: 1, address: k, body: "old", type: 1, date: Date.now() - 60_000, read: false }]);
		const agent = await createAgent(cookie, [{ line: 0, read: true }], "new");
		expect(conv((await v1(agent, "/conversations")).data, k).unread).toBe(0);
		await upload(phone.token, [{ localId: 2, subId: 1, address: k, body: "new", type: 1, date: Date.now() + 1000, read: false }]);
		expect(conv((await v1(agent, "/conversations")).data, k).unread).toBe(1);
	});

	it("archives until a new message arrives; stars and pins are per user", async () => {
		const phone = await phoneWithLine("P", 1);
		const k = unique();
		await upload(phone.token, [{ localId: 1, subId: 1, address: k, body: "one", type: 1, date: Date.now(), read: true }]);
		const path = `/conversations/${phone.lineId}/${k}/state`;
		await v1(phone.token, path, { method: "POST", body: { archived: true, starred: true } });
		expect(conv((await v1(phone.token, "/conversations?view=inbox")).data, k)).toBeUndefined();
		expect(conv((await v1(phone.token, "/conversations?view=archive")).data, k)).toBeTruthy();
		expect(conv((await v1(phone.token, "/conversations?view=starred")).data, k)).toBeTruthy();
		await upload(phone.token, [{ localId: 2, subId: 1, address: k, body: "two", type: 1, date: Date.now() + 5000, read: false }]);
		expect(conv((await v1(phone.token, "/conversations?view=inbox")).data, k).snippet).toBe("two");
	});

	it("keeps drafts per user", async () => {
		const phone = await phoneWithLine("P", 1);
		const k = unique();
		const r = await v1(phone.token, "/drafts", { method: "PUT", body: { line: phone.lineId, to: k, body: "half written" } });
		expect(r.status).toBe(200);
		const drafts = (await v1(phone.token, "/conversations?view=drafts")).data;
		expect(conv(drafts, k).draft).toBe("half written");
		const { data: views } = await v1(phone.token, "/views");
		expect(views.groups[2].views.find((v: any) => v.id === "drafts").count).toBeGreaterThan(0);
	});
});

describe("permissions", () => {
	it("limits agents to their lines and permissions", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 2);
		const cookie = await login();
		const ka = unique();
		const kb = unique();
		await upload(a.token, [{ localId: 1, subId: 1, address: ka, body: "line a", type: 1, date: Date.now() }]);
		await upload(b.token, [{ localId: 1, subId: 2, address: kb, body: "line b", type: 1, date: Date.now() }]);
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true }]);

		const me = (await v1(agent, "/me")).data;
		expect(me.user.kind).toBe("agent");
		expect(me.lines.map((l: any) => l.id)).toEqual([a.lineId]);
		const all = (await v1(agent, "/conversations?view=all")).data;
		expect(conv(all, ka)).toBeTruthy();
		expect(conv(all, kb)).toBeUndefined();
		expect((await v1(agent, `/conversations/${b.lineId}/${kb}`)).status).toBe(404);
		expect((await v1(agent, "/send", { method: "POST", body: { line: a.lineId, to: "1", body: "x" } })).status).toBe(403);
		expect((await v1(agent, `/conversations/${a.lineId}/${ka}/spam`, { method: "POST", body: { spam: true } })).status).toBe(403);
		// Owner-only administration.
		expect((await v1(agent, "/users")).status).toBe(403);
	});

	it("lets the owner change grants, and a member pair their own phone", async () => {
		const cookie = await login();
		const name = `m${unique()}`;
		const created = await v1(cookie, "/users", { method: "POST", body: { username: name, kind: "member", password: "member-pass-1" } });
		expect(created.status).toBe(201);
		// The member's own phone lines are theirs; nobody else's.
		const own = await phoneWithLine("Member phone", 5, name);
		const k = unique();
		await upload(own.token, [{ localId: 1, subId: 5, address: k, body: "mine", type: 1, date: Date.now() }]);
		const me = (await v1(own.token, "/me")).data;
		expect(me.lines).toEqual([expect.objectContaining({ id: own.lineId, read: true, send: true, organize: true })]);
		// The owner sees the member's line too.
		expect(conv((await v1(cookie, "/conversations?view=all")).data, k)).toBeTruthy();
		// Disabling cuts the member off.
		await v1(cookie, `/users/${created.data.id}`, { method: "PATCH", body: { disabled: true } });
		expect((await v1(own.token, "/me")).status).toBe(401);
	});

	it("shares spam and trash between users", async () => {
		const phone = await phoneWithLine("P", 1);
		const cookie = await login();
		const k = unique();
		await upload(phone.token, [{ localId: 1, subId: 1, address: k, body: "buy now", type: 1, date: Date.now() }]);
		const agent = await createAgent(cookie, [{ line: phone.lineId, read: true, organize: true }]);
		expect((await v1(agent, `/conversations/${phone.lineId}/${k}/spam`, { method: "POST", body: { spam: true } })).status).toBe(200);
		expect(conv((await v1(cookie, "/conversations?view=inbox")).data, k)).toBeUndefined();
		expect(conv((await v1(cookie, "/conversations?view=spam")).data, k)).toBeTruthy();
		const changes = (await v1(phone.token, "/changes?since=0")).data;
		expect(changes.messages.some((m: any) => m.addressKey === k && m.spam)).toBe(true);
	});

	it("creates and revokes API keys", async () => {
		const cookie = await login();
		const k = await v1(cookie, "/keys", { method: "POST", body: { name: "cli" } });
		expect(k.status).toBe(201);
		expect((await v1(k.data.key, "/me")).data.user.kind).toBe("owner");
		await v1(cookie, `/keys/${k.data.id}`, { method: "DELETE" });
		expect((await v1(k.data.key, "/me")).status).toBe(401);
	});
});

describe("web pages", () => {
	it("renders every view, a conversation, compose and settings", async () => {
		const phone = await phoneWithLine("Web phone", 1);
		const k = unique();
		await upload(phone.token, [{ localId: 1, subId: 1, address: k, body: "web hello", type: 1, date: Date.now(), read: false }]);
		const cookie = await login();
		await createAgent(cookie, [{ line: phone.lineId, read: true }]);
		for (const view of ["inbox", "starred", "all", "archive", "sent", "drafts", "spam", "trash", `line:${phone.lineId}`]) {
			const res = await SELF.fetch(`${BASE}/v/${view}`, { headers: { cookie } });
			expect(res.status, view).toBe(200);
		}
		const page = await SELF.fetch(`${BASE}/c/${phone.lineId}/${k}`, { headers: { cookie } });
		expect(await page.text()).toContain("web hello");
		// Opening it in the browser marked it read for this user.
		expect(conv((await v1(cookie, "/conversations")).data, k).unread).toBe(0);
		for (const path of ["/compose", "/settings"]) {
			expect((await SELF.fetch(`${BASE}${path}`, { headers: { cookie } })).status, path).toBe(200);
		}
		const send = await SELF.fetch(`${BASE}/send`, {
			method: "POST",
			headers: { cookie, origin: BASE, "content-type": "application/x-www-form-urlencoded" },
			body: `line=${phone.lineId}&to=${k}&body=from+web&action=send`,
			redirect: "manual",
		});
		expect(send.status).toBe(302);
		const claim = await (await device(phone.token, "/outbox")).json<{ items: any[] }>();
		expect(claim.items.map((i) => i.body)).toContain("from web");
	});
});
