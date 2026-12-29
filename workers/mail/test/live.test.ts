// Every change is announced at once to every open screen, and asking again costs next to nothing however much mail there is.
import { createExecutionContext, env, runInDurableObject, SELF, waitOnExecutionContext } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken } from "@coco/auth-sdk/testing";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { encryptString } from "@coco/worker-kit";
import worker from "../src/index";

const BASE = "https://mail.cocoparrot.com";
const OWNER = { authorization: `Bearer ${fakeAccessToken(FAKE_USERS.owner)}` };
const DOMAIN = 701, GMAIL = 702;

const call = async (path: string, body?: unknown) => {
	const res = await SELF.fetch(`${BASE}${path}`, { method: body ? "POST" : "GET", headers: { "content-type": "application/json", ...OWNER }, body: body ? JSON.stringify(body) : undefined });
	expect(res.status).toBe(200);
	return res.json<any>();
};
const store = (account: number, id: string, labels: string[], date = 1000, tier: string | null = null) =>
	env.DB.prepare("INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread,tier) VALUES (?,?,?,?,'s',?,?,?)").bind(account, id, id, date, JSON.stringify(labels), labels.includes("UNREAD") ? 1 : 0, tier);

const open: WebSocket[] = [];
async function screen() {
	const { webSocket: ws } = await SELF.fetch(`${BASE}/ws`, { headers: { upgrade: "websocket", ...OWNER } });
	const got: string[] = [];
	ws!.addEventListener("message", (e) => void got.push(String(e.data)));
	ws!.accept();
	open.push(ws!);
	return { ws: ws!, got, told: (event: unknown) => vi.waitFor(() => expect(got).toContain(JSON.stringify(event))) };
}
const changed = (accountId: number) => ({ type: "mailbox", accountId });

beforeAll(async () => {
	await env.DB.batch([
		env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier) VALUES (?,'live.test','-','domain','important')").bind(DOMAIN),
		env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,history_id) VALUES (?,'live@gmail.test',?,'google','normal','1')").bind(GMAIL, await encryptString(env.TOKEN_ENC_KEY, "refresh")),
	]);
});
afterEach(async () => {
	vi.restoreAllMocks();
	for (const ws of open.splice(0)) ws.close();
	await env.DB.prepare("DELETE FROM mail_messages").run();
});

describe("live events", () => {
	it("answers a ping without waking the hub", async () => {
		const { ws, got } = await screen();
		ws.send("ping");
		await vi.waitFor(() => expect(got).toEqual(["pong"]));
		await runInDurableObject(env.HUB.get(env.HUB.idFromName("main")), (_, state) => expect(state.getWebSockets().some((s) => state.getWebSocketAutoResponseTimestamp(s))).toBe(true));
	});

	it.each<[string, string, unknown]>([
		["read", "seen", { seen: true }],
		["starred", "modify", { add: ["STARRED"] }],
		["archived", "modify", { remove: ["INBOX"] }],
		["moved to another importance", "tier", { tier: "noise" }],
	])("tells every screen that a mail was %s", async (_, action, body) => {
		await store(DOMAIN, "m1", ["INBOX", "UNREAD"]).run();
		const [web, phone] = [await screen(), await screen()];
		await call(`/api/messages/${DOMAIN}/m1/${action}`, body);
		await Promise.all([web.told(changed(DOMAIN)), phone.told(changed(DOMAIN))]);
	});

	it("tells them that an account's importance changed", async () => {
		const web = await screen();
		await call(`/api/accounts/${DOMAIN}/tier`, { tier: "important" });
		await web.told({ type: "accounts" });
	});

	it("stores what Gmail answers to a change, tells the screens, and is quiet when the same comes back in the history", async () => {
		await store(GMAIL, "g1", ["INBOX", "UNREAD"]).run();
		const asked: string[] = [];
		vi.spyOn(globalThis, "fetch").mockImplementation(async (input) => {
			const url = new URL(input instanceof Request ? input.url : String(input));
			asked.push(url.pathname);
			if (url.pathname.endsWith("/token")) return Response.json({ access_token: "a", expires_in: 3600 });
			if (url.pathname.endsWith("/modify")) return Response.json({ id: "g1", threadId: "g1", labelIds: ["INBOX", "STARRED"] });
			if (url.pathname.endsWith("/history")) return Response.json({ historyId: "2", history: [{ labelsRemoved: [{ message: { id: "g1" } }] }] });
			if (url.pathname.endsWith("/messages/g1")) return Response.json({ id: "g1", threadId: "g1", labelIds: ["STARRED", "INBOX"], internalDate: "1000" });
			throw new Error(`unexpected ${url}`);
		});
		const web = await screen();
		await call(`/api/messages/${GMAIL}/g1/seen`, { seen: true });
		await web.told(changed(GMAIL));
		expect(asked.some((p) => p.endsWith("/history"))).toBe(false);
		expect(await env.DB.prepare("SELECT labels, unread FROM mail_messages WHERE id='g1'").first()).toEqual({ labels: '["INBOX","STARRED"]', unread: 0 });
		expect(await call(`/api/accounts/${GMAIL}/sync`, {})).toEqual({ changed: 0, deleted: 0 });
	});
});

describe("the counts", () => {
	it("stay what counting would give, whatever is written", async () => {
		const LABELS = ["INBOX", "UNREAD", "STARRED", "SPAM", "TRASH"], TIERS = [null, "urgent", "noise"];
		let seed = 7;
		const pick = (n: number) => Math.floor(((seed = (seed * 48271) % 2147483647) / 2147483647) * n); // the same every time
		const some = () => LABELS.filter(() => pick(2));
		const st = [];
		for (let i = 0; i < 300; i++) {
			const account = pick(2) ? DOMAIN : GMAIL, id = `r${pick(40)}`, labels = some();
			const what = pick(4);
			if (what === 0) st.push(env.DB.prepare("DELETE FROM mail_messages WHERE account_id=? AND id=?").bind(account, id));
			else if (what === 1) st.push(env.DB.prepare("UPDATE mail_messages SET tier=? WHERE account_id=? AND id=?").bind(TIERS[pick(3)], account, id));
			else st.push(env.DB.prepare(
				`INSERT INTO mail_messages (account_id,id,thread_id,internal_date,labels,unread) VALUES (?,?,?,1,?,?)
				 ON CONFLICT(account_id,id) DO UPDATE SET labels=excluded.labels, unread=excluded.unread`).bind(account, id, id, JSON.stringify(labels), labels.includes("UNREAD") ? 1 : 0));
		}
		await env.DB.batch(st);
		const { results: kept } = await env.DB.prepare("SELECT * FROM mail_unread_counts WHERE inbox OR starred OR anywhere ORDER BY account_id, tier").all();
		const { results: counted } = await env.DB.prepare(
			`SELECT * FROM (SELECT account_id, COALESCE(tier,'') AS tier, SUM(labels LIKE '%"INBOX"%') AS inbox, SUM(labels LIKE '%"STARRED"%') AS starred,
			   SUM(labels NOT LIKE '%"SPAM"%' AND labels NOT LIKE '%"TRASH"%') AS anywhere FROM mail_messages WHERE unread=1 GROUP BY 1, 2) WHERE inbox OR starred OR anywhere ORDER BY account_id, tier`).all();
		expect(counted.length).toBeGreaterThan(3);
		expect(kept).toEqual(counted);
	});

	it("reach the sidebar, by the mail's own importance or its account's", async () => {
		await env.DB.batch([store(DOMAIN, "a", ["INBOX", "UNREAD"]), store(DOMAIN, "b", ["INBOX", "UNREAD", "STARRED"], 1, "noise"), store(GMAIL, "c", ["UNREAD"]), store(GMAIL, "d", ["INBOX"])]);
		const { groups } = await call("/api/views");
		const unread = Object.fromEntries(groups.flatMap((g: any) => g.views).map((v: any) => [v.id, v.unread]));
		expect(unread).toMatchObject({ inbox: 2, unread: 3, STARRED: 1, important: 1, noise: 1, normal: 0 });
	});
});

describe("asking again", () => {
	it("reads a page, not the mailbox", async () => {
		for (let i = 0; i < 3000; i += 100) await env.DB.batch(Array.from({ length: 100 }, (_, j) => store(j % 2 ? DOMAIN : GMAIL, `b${i + j}`, (i + j) % 3 ? ["INBOX"] : ["INBOX", "UNREAD"], i + j)));
		let rows = 0;
		const count = <T extends { meta: { rows_read?: number } }>(r: T) => ((rows += r.meta.rows_read ?? 0), r);
		const counted = (s: D1PreparedStatement): D1PreparedStatement => ({ bind: (...v: unknown[]) => counted(s.bind(...v)), all: async () => count(await s.all()), run: async () => count(await s.run()), first: async () => count(await s.all()).results[0] ?? null }) as never;
		const DB = { prepare: (sql: string) => counted(env.DB.prepare(sql)) };
		const cost = async (path: string) => {
			rows = 0;
			const ctx = createExecutionContext();
			const res = await worker.fetch!(new Request(`${BASE}${path}`, { headers: OWNER }) as never, { ...env, DB } as never, ctx);
			await waitOnExecutionContext(ctx);
			expect(res.status).toBe(200);
			return rows;
		};
		const costs = { counts: await cost("/api/views"), inbox: await cost("/api/inbox?view=inbox"), all: await cost("/api/inbox?view=all"), accounts: await cost("/api/accounts") };
		console.warn("rows read", JSON.stringify(costs));
		for (const n of Object.values(costs)) expect(n).toBeLessThan(150);
		expect(costs.inbox).toBeGreaterThan(0);
		expect((await call("/api/inbox?view=inbox")).items).toHaveLength(30);
	});
});
