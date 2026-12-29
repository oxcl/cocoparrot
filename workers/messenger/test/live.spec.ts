// Live updates (docs/SHARED.md §13): every write tells the open screens of everyone who sees it, and nobody else.
import { env, SELF } from "cloudflare:test";
import { beforeAll, describe, expect, it, vi } from "vitest";
import { BASE, createAgent, createUser, device, incoming, installationId, login, phoneWithLine, register, settle, signIn, unique, upload, v1 } from "./helpers";

type Auth = { cookie: string } | { authorization: string };

const socket = (headers: Record<string, string>) => SELF.fetch(`${BASE}/api/v1/live`, { headers: { upgrade: "websocket", ...headers } });

async function screen(auth: Auth) {
	const res = await socket(auth as Record<string, string>);
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const says: { rev: number; after?: number }[] = [];
	let closed: number | null = null;
	ws.addEventListener("message", (e) => void says.push(JSON.parse(String(e.data))));
	ws.addEventListener("close", (e) => void (closed = e.code));
	ws.accept();
	await vi.waitFor(() => expect(says).toHaveLength(1));
	return { says, closed: () => closed };
}
type Screen = Awaited<ReturnType<typeof screen>>;

/** How many changes a screen hears of while `what` happens. */
async function heard(s: Screen, what: () => Promise<unknown>) {
	await settle();
	const before = s.says.length;
	await what();
	await settle();
	return s.says.length - before;
}

const page = (cookie: string, path: string, init: RequestInit = {}) => SELF.fetch(BASE + path, { redirect: "manual", ...init, headers: { cookie, origin: BASE, ...init.headers } });

describe("live updates", () => {
	let owner: string, phone: string, lineId: number, web: Screen, member: Awaited<ReturnType<typeof createUser>>, stranger: Screen;
	const now = Date.now();

	beforeAll(async () => {
		owner = await login();
		({ token: phone, lineId } = await phoneWithLine());
		member = await createUser(owner, "member", []);
		web = await screen({ cookie: owner });
		stranger = await screen({ authorization: `Bearer ${signIn(member.username)}` });
	});

	it("tells the owner's screens of every kind of change, and someone without the line of none", async () => {
		const key = "5550001111";
		const conv = `/conversations/${lineId}/${key}`;
		const post = (path: string, body: object) => v1(owner, path, { method: "POST", body });
		const fromPhone = (path: string, body: object) => device(phone, path, { method: "POST", body: JSON.stringify(body) });
		let outbox = "";
		let draft = "";
		const changes: Record<string, () => Promise<unknown>> = {
			"a new message": () => upload(phone, [incoming(1, "+15550001111", now)]),
			"read on the phone": () => upload(phone, [incoming(1, "+15550001111", now, { read: true })]),
			"a sent one": () => upload(phone, [incoming(2, "+15550001111", now + 1, { type: 2, read: true })]),
			"a message with a picture": () => upload(phone, [incoming(-1, "+15550001111", now + 2, { attachments: [{ type: "image/png" }] })]),
			"its picture": async () => {
				const { wanted } = await (await device(phone, "/attachments")).json<{ wanted: { id: string }[] }>();
				await device(phone, `/attachments/${wanted[0].id}`, { method: "PUT", body: "a picture" });
			},
			starred: () => post(`${conv}/state`, { starred: true }),
			spam: () => post(`${conv}/spam`, { spam: true }),
			trash: () => post(`${conv}/trash`, { trashed: true }),
			"one message": async () => post("/messages/action", { ids: [`${(await (await device(phone, "/me")).json<{ id: string }>()).id}:1`], action: "restore" }),
			"a draft": async () => (draft = (await v1(owner, "/drafts", { method: "PUT", body: { line: lineId, to: key, body: "Hi" } })).data.id),
			"a deleted draft": () => v1(owner, `/drafts/${draft}`, { method: "DELETE" }),
			"a cleared draft": () => v1(owner, "/drafts", { method: "PUT", body: { line: lineId, to: key, body: "" } }),
			"a message to send": async () => (outbox = (await post("/send", { line: lineId, to: key, body: "Hello" })).data.id),
			"claimed by the phone": () => device(phone, "/outbox"),
			"sent by the phone": () => fromPhone(`/outbox/${outbox}`, { status: "sent" }),
			"a renamed line": () => v1(owner, `/lines/${lineId}`, { method: "PATCH", body: { label: "Work" } }),
			"another SIM": () => fromPhone("/lines", { lines: [{ subId: 1, slot: 0 }, { subId: 2, slot: 1 }] }),
			"a phone back after a while": async () => {
				await env.DB.prepare("UPDATE messenger_devices SET last_seen_at = 1").run();
				await device(phone, "/me");
			},
			"a removed phone": async () => v1(owner, `/devices/${(await (await device(phone, "/me")).json<{ id: string }>()).id}`, { method: "DELETE" }),
		};
		const quiet = await heard(stranger, async () => {
			for (const [name, change] of Object.entries(changes)) expect(await heard(web, change), name).toBeGreaterThan(0);
		});
		expect(quiet).toBe(0);
	}, 20_000);

	it("says nothing when nothing changed", async () => {
		const p = await phoneWithLine("Quiet");
		const messages = [incoming(1, "+15550002222", now, { read: true })];
		const sims = () => device(p.token, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId: 1, slot: 0, number: "+15550001" }] }) });
		await upload(p.token, messages);
		expect(
			await heard(web, async () => {
				await upload(p.token, messages);
				await sims();
				await device(p.token, "/outbox");
				await v1(owner, "/views");
				await v1(owner, `/conversations/${p.lineId}/5550002222`);
				expect((await page(owner, `/c/${p.lineId}/5550002222`)).status).toBe(200);
			}),
		).toBe(0);
	});

	it("tells others who can read the line, and somebody whose permissions change", async () => {
		const p = await phoneWithLine("Shared");
		const grants = (list: object[]) => v1(owner, `/users/${member.id}`, { method: "PATCH", body: { grants: list } });
		expect(await heard(stranger, () => grants([{ line: p.lineId, read: true }]))).toBe(1);
		expect(await heard(stranger, () => upload(p.token, [incoming(1, "+15550003333", now)]))).toBe(1);
		// What the owner reads is the owner's own.
		expect(await heard(stranger, () => v1(owner, `/conversations/${p.lineId}/5550003333/state`, { method: "POST", body: { read: true } }))).toBe(0);
		expect(await heard(stranger, () => grants([]))).toBe(1);
		expect(await heard(stranger, () => upload(p.token, [incoming(2, "+15550003333", now)]))).toBe(0);
	});

	it("gives a page what it needs to notice a change since it was read", async () => {
		const before = Date.now();
		const html = await (await page(owner, "/v/inbox")).text();
		const since = Number(html.match(/<body data-changes="\/api\/v1\/live" data-since="(\d+)">/)?.[1]);
		expect(since).toBeGreaterThan(before - 1000);
		expect(since).toBeLessThanOrEqual(Date.now());
		expect(await (await SELF.fetch(`${BASE}/login`)).text()).not.toContain("data-changes");
	});

	it("is only for sign-ins, from this site", async () => {
		expect((await socket({})).status).toBe(401);
		expect((await socket({ cookie: owner, origin: "https://evil.test" })).status).toBe(403);
		expect((await socket({ authorization: `Bearer ${await createAgent(owner, [{ line: 0, read: true }])}` })).status).toBe(403);
		expect((await page(owner, "/api/v1/live")).status).toBe(426);
	});

	it("closes the screens of a sign-in that ends here", async () => {
		const cookie = await login(member.username);
		const [tab, other] = [await screen({ cookie }), stranger];
		await page(cookie, "/logout", { method: "POST" });
		await vi.waitFor(() => expect(tab.closed()).toBe(4001));
		expect(other.closed()).toBeNull();

		const installation = installationId();
		const token = signIn();
		await register(token, { installationId: installation, name: unique() });
		const old = await screen({ authorization: `Bearer ${token}` });
		await register(signIn(), { installationId: installation, name: "Again" });
		await vi.waitFor(() => expect(old.closed()).toBe(4001));

		await v1(owner, `/users/${member.id}`, { method: "PATCH", body: { disabled: true } });
		await vi.waitFor(() => expect(other.closed()).toBe(4001));
	});
});
