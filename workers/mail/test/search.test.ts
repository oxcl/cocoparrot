// GET /api/search, the shared contract (docs/SHARED.md §3), through the real Worker on a migrated local D1: the index
// tier over the FTS index (fed text folded like @coco/items' normalize), Proton's decrypt-scan, and the upstream tier
// fanned out over the accounts' providers (Gmail faked at the fetch level).
import { env, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken } from "@coco/auth-sdk/testing";
import { encryptString } from "@coco/worker-kit";
import { describe, expect, it, vi } from "vitest";
import { ftsMigration } from "./fts-schema";

const BASE = "https://mail.cocoparrot.com";
const OWNER = { authorization: `Bearer ${fakeAccessToken(FAKE_USERS.owner)}` };
let seq = 0;
const unique = () => `w${Date.now().toString(36)}x${++seq}`;

async function search(qs: string, auth: Record<string, string> = OWNER) {
	const res = await SELF.fetch(`${BASE}/api/search?${qs}`, { headers: auth });
	return { status: res.status, data: (await res.json()) as any };
}
const find = (q: string, extra = "", auth?: Record<string, string>) => search(`q=${encodeURIComponent(q)}${extra}`, auth);
const ids = async (q: string, extra = "") => (await find(q, extra)).data.items.map((i: any) => i.data.id);

async function account(email: string, extra: { provider?: string; tier?: string; refreshToken?: string } = {}) {
	const token = extra.refreshToken ? await encryptString(env.TOKEN_ENC_KEY, extra.refreshToken) : "-";
	const r = await env.DB.prepare("INSERT INTO accounts (email, refresh_token_enc, provider, tier) VALUES (?, ?, ?, ?) RETURNING id")
		.bind(email, token, extra.provider ?? "google", extra.tier ?? "normal")
		.first<{ id: number }>();
	return r!.id;
}
type Msg = { subject?: string; from?: string; to?: string; snippet?: string; labels?: string[]; unread?: number; thread?: string };
async function message(accountId: number, id: string, date: number, m: Msg = {}) {
	await env.DB.prepare(
		"INSERT INTO messages (account_id, id, thread_id, internal_date, subject, from_addr, to_addr, snippet, labels, unread) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
	)
		.bind(accountId, id, m.thread ?? `t-${id}`, date, m.subject ?? "", m.from ?? "someone@example.com", m.to ?? "me@example.com", m.snippet ?? "", JSON.stringify(m.labels ?? ["INBOX"]), m.unread ?? 0)
		.run();
}

describe("migration 0021", () => {
	it("is exactly the FTS schema built from @coco/items' sqlFold", () => {
		const migrations = (env as unknown as { TEST_MIGRATIONS: { name: string; queries: string[] }[] }).TEST_MIGRATIONS;
		const m = migrations.find((x) => x.name.startsWith("0021_"));
		const squash = (s: string) => s.replace(/^(--.*\n)+/, "").replace(/\s+/g, " ").replace(/;\s*$/, "").trim();
		expect(m!.queries.map(squash)).toEqual(ftsMigration().map(squash));
	});

	it("rebuilds the index from the rows already there, folded, and keeps it folded on insert and update", async () => {
		const acc = await account(`${unique()}@fold.test`);
		await message(acc, "pre1", 1000, { subject: "مدرسة كبيرة", snippet: "۴۲ نفر" });
		await env.DB.prepare("DELETE FROM msg_fts").run(); // as if the row predated the index
		const migration = (env as unknown as { TEST_MIGRATIONS: { name: string; queries: string[] }[] }).TEST_MIGRATIONS.find((x) => x.name.startsWith("0021_"))!;
		for (const q of migration.queries) await env.DB.prepare(q).run();
		const indexed = (id: string) =>
			env.DB.prepare("SELECT subject, snippet FROM msg_fts WHERE rowid = (SELECT rowid FROM messages WHERE account_id = ? AND id = ?)").bind(acc, id).first<{ subject: string; snippet: string }>();
		expect(await indexed("pre1")).toEqual({ subject: "مدرسه کبیره", snippet: "42 نفر" });
		await message(acc, "new1", 1001, { subject: "رؤيا" });
		expect((await indexed("new1"))!.subject).toBe("رویا");
		await env.DB.prepare("UPDATE messages SET subject = 'إبراهيم' WHERE account_id = ? AND id = 'new1'").bind(acc).run();
		expect((await indexed("new1"))!.subject).toBe("ابراهیم");
	});
});

describe("GET /api/search, index tier", () => {
	it("folds letter variants, digits, harakat, zero-width characters, accents and case", async () => {
		const acc = await account(`${unique()}@fold.test`);
		const w = unique();
		const t = Date.now() - 100_000;
		await message(acc, "f1", t, { subject: `على ${w}` });
		await message(acc, "f2", t + 1, { subject: `علی ${w}` });
		await message(acc, "f3", t + 2, { snippet: `سلام عَلِيّ ${w}` });
		await message(acc, "f4", t + 3, { subject: `کد ۱۲۳۴ ${w}` });
		await message(acc, "f5", t + 4, { subject: `می‌خواهم ${w}` });
		await message(acc, "f6", t + 5, { subject: `Café ÉCOLE ${w}` });
		await message(acc, "f7", t + 6, { subject: `كتاب ${w}` });
		expect(await ids(`علي ${w}`)).toEqual(["f3", "f2", "f1"]);
		expect(await ids(`علی ${w}`)).toEqual(["f3", "f2", "f1"]);
		expect(await ids(`1234 ${w}`)).toEqual(["f4"]);
		expect(await ids(`۱۲۳۴ ${w}`)).toEqual(["f4"]);
		expect(await ids(`میخواهم ${w}`)).toEqual(["f5"]);
		expect(await ids(`cafe ecole ${w}`)).toEqual(["f6"]);
		expect(await ids(`کتاب ${w}`)).toEqual(["f7"]);
		expect(await ids(`كت ${w}`)).toEqual(["f7"]); // words match as prefixes
	});

	it("answers CocoItems that keep the whole row in data", async () => {
		const email = `${unique()}@shape.test`;
		const acc = await account(email, { tier: "important" });
		const w = unique();
		await message(acc, "s1", 1_700_000_000_000, { subject: `Hello ${w}`, from: "Ann <ann@x.test>", to: "me@x.test", snippet: "snip", labels: ["INBOX", "UNREAD"], unread: 1, thread: "th1" });
		await message(acc, "s2", 1_700_000_000_001, { subject: `Re: Hello ${w}`, labels: ["SENT"], thread: "th1" });
		const { status, data } = await find(`hello ${w}`);
		expect(status).toBe(200);
		expect(data.q).toBe(`hello ${w}`);
		expect(data.tier).toBe("index");
		expect(data.next).toBeNull();
		expect(data.items[1]).toEqual({
			app: "mail",
			id: `${acc}:s1`,
			container: String(acc),
			containerName: email,
			thread: `${acc}:th1`,
			date: 1_700_000_000_000,
			title: `Hello ${w}`,
			who: "Ann <ann@x.test>",
			snippet: "snip",
			unread: true,
			fromMe: false,
			data: {
				account_id: acc,
				account_email: email,
				id: "s1",
				thread_id: "th1",
				internal_date: 1_700_000_000_000,
				subject: `Hello ${w}`,
				from_addr: "Ann <ann@x.test>",
				to_addr: "me@x.test",
				snippet: "snip",
				delivery: null,
				unread: 1,
				tier: "important",
				labels: ["INBOX", "UNREAD"],
			},
		});
		expect(data.items[0]).toMatchObject({ id: `${acc}:s2`, fromMe: true, unread: false });
	});

	it("pages are append-only: no gaps, no repeats, even with equal dates across accounts", async () => {
		const [a, b] = [await account(`${unique()}@page.test`), await account(`${unique()}@page.test`)];
		const w = unique();
		for (let i = 0; i < 40; i++) await message(i % 2 ? a : b, `p${i}`, 5000 + Math.floor(i / 6), { subject: `page ${w}` });
		const seen: string[] = [];
		let cursor: string | null = null;
		let pages = 0;
		do {
			const { data } = await find(w, `&limit=7${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`);
			seen.push(...data.items.map((i: any) => i.id));
			cursor = data.next;
			pages++;
		} while (cursor && pages < 20);
		expect(pages).toBe(6);
		expect(seen).toHaveLength(40);
		expect(new Set(seen).size).toBe(40);
		const dates = seen.map((id) => Number(id.split(":p")[1]));
		expect(dates.map((i) => Math.floor(i / 6))).toEqual([...dates.map((i) => Math.floor(i / 6))].sort((x, y) => y - x));
	});

	it("from:, to:, in:/account:, tier:, is:unread and container filter; spam and trash never show", async () => {
		const workEmail = `${unique()}@work.test`;
		const [work, home] = [await account(workEmail, { tier: "updates" }), await account(`${unique()}@home.test`)];
		const w = unique();
		await message(work, "a1", 100, { subject: w, from: "boss@corp.test", unread: 1 });
		await message(work, "a2", 101, { subject: w, to: "team@corp.test" });
		await message(home, "a3", 102, { subject: w, from: "mom@family.test" });
		await message(home, "a4", 103, { subject: w, labels: ["SPAM"] });
		await message(home, "a5", 104, { subject: w, labels: ["TRASH"] });
		expect(await ids(w)).toEqual(["a3", "a2", "a1"]);
		expect(await ids(`${w} from:boss`)).toEqual(["a1"]);
		expect(await ids(`${w} to:team`)).toEqual(["a2"]);
		expect(await ids(`${w} in:work.test`)).toEqual(["a2", "a1"]);
		expect(await ids(`${w} account:home`)).toEqual(["a3"]);
		expect(await ids(`${w} tier:updates`)).toEqual(["a2", "a1"]);
		expect(await ids(`${w} is:unread`)).toEqual(["a1"]);
		expect(await ids(w, `&container=${home}`)).toEqual(["a3"]);
		expect((await find(w, "&container=abc")).status).toBe(400);
	});

	it("finds Proton's encrypted rows by decrypting them", async () => {
		const acc = await account(`${unique()}@proton.test`, { provider: "proton" });
		const w = unique();
		const enc = async (s: string) => `enc:${await encryptString(env.TOKEN_ENC_KEY, s)}`;
		await env.DB.prepare("INSERT INTO messages (account_id, id, thread_id, internal_date, subject, from_addr, to_addr, snippet, labels, unread) VALUES (?, 'pm1', 'pt1', 10, ?, ?, ?, '', '[\"INBOX\"]', 0)")
			.bind(acc, await enc(`Secret علي ${w}`), await enc("spy@proton.test"), await enc("me@proton.test"))
			.run();
		const { data } = await find(`علی ${w}`);
		expect(data.items).toHaveLength(1);
		expect(data.items[0]).toMatchObject({ id: `${acc}:pm1`, title: `Secret علي ${w}`, who: "spy@proton.test" });
		expect((await find(`${w} from:spy`)).data.items).toHaveLength(1);
		expect((await find(`${w} from:other`)).data.items).toHaveLength(0);
	});

	it("members only find mail of the accounts they were granted", async () => {
		const [mine, other] = [await account(`${unique()}@grant.test`), await account(`${unique()}@grant.test`)];
		const w = unique();
		await message(mine, "g1", 10, { subject: w });
		await message(other, "g2", 11, { subject: w });
		const r = await SELF.fetch(`${BASE}/api/members`, { method: "POST", headers: { ...OWNER, "content-type": "application/json" }, body: JSON.stringify({ username: unique(), scopes: ["read"], accounts: [mine] }) });
		const member = (await r.json()) as { authUserId: number };
		const auth = { authorization: `Bearer ${fakeAccessToken(member.authUserId)}` };
		expect((await find(w, "", auth)).data.items.map((i: any) => i.data.id)).toEqual(["g1"]);
		expect((await find(w, `&container=${other}`, auth)).data.items).toEqual([]);
	});

	it("an empty query answers nothing; bad input is a 400", async () => {
		expect((await find("  ")).data).toEqual({ q: "  ", tier: "index", items: [], next: null });
		for (const extra of ["&cursor=nope", "&limit=0", "&limit=500", "&tier=device"]) expect((await find("x", extra)).status, extra).toBe(400);
	});
});

describe("GET /api/search, upstream tier", () => {
	it("asks every readable account's provider in parallel, stores the hits, merges them newest first", async () => {
		const w = unique();
		const [g1, g2, broken] = [
			await account(`${unique()}@g1.test`, { refreshToken: "rt-1" }),
			await account(`${unique()}@g2.test`, { refreshToken: "rt-2" }),
			await account(`${unique()}@broken.test`, { refreshToken: "rt-3" }),
		];
		await account(`${unique()}@local.test`, { provider: "domain" }); // no provider search: never asked
		// Gmail, per account (told apart by the access token its refresh token was exchanged for).
		const mailbox: Record<string, { id: string; date: number }[]> = {
			"at-rt-1": [{ id: "u1", date: 3000 }, { id: "u3", date: 1000 }],
			"at-rt-2": [{ id: "u2", date: 2000 }],
		};
		const asked: string[] = [];
		const realFetch = globalThis.fetch;
		const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
			const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
			if (url.href === "https://oauth2.googleapis.com/token") {
				const rt = new URLSearchParams(String(init?.body)).get("refresh_token");
				return new Response(JSON.stringify({ access_token: `at-${rt}`, expires_in: 3600 }));
			}
			if (url.hostname === "gmail.googleapis.com") {
				const token = new Headers(init?.headers).get("authorization")!.slice("Bearer ".length);
				if (!(token in mailbox)) return new Response("backend error", { status: 500 });
				const path = url.pathname.replace("/gmail/v1/users/me/", "");
				if (path === "messages") {
					asked.push(`${token} ${url.searchParams.get("q")} ${url.searchParams.get("maxResults")}`);
					return new Response(JSON.stringify({ messages: mailbox[token].map((m) => ({ id: m.id })) }));
				}
				const m = mailbox[token].find((x) => path === `messages/${x.id}`)!;
				return new Response(
					JSON.stringify({ id: m.id, threadId: `th-${m.id}`, internalDate: String(m.date), labelIds: ["INBOX"], snippet: `found ${w}`, payload: { headers: [{ name: "Subject", value: `Café ${w}` }, { name: "From", value: "x@y.test" }] } }),
				);
			}
			return realFetch(input, init);
		});
		try {
			const { status, data } = await find(`Café ${w} from:x`, "&tier=upstream&limit=5");
			expect(status).toBe(200);
			expect(data.tier).toBe("upstream");
			expect(data.next).toBeNull();
			expect(data.items.map((i: any) => i.id)).toEqual([`${g1}:u1`, `${g2}:u2`, `${g1}:u3`]);
			expect(data.items[0]).toMatchObject({ app: "mail", title: `Café ${w}`, containerName: expect.stringContaining("@g1.test") });
			// The provider got the words as typed (not folded), and the limit per account.
			expect(asked.filter((a) => a.includes(w)).sort()).toEqual([`at-rt-1 Café ${w} from:x 5`, `at-rt-2 Café ${w} from:x 5`]);
			void broken;
		} finally {
			spy.mockRestore();
		}
		// What the providers found is in the index from now on.
		expect(await ids(`cafe ${w}`)).toEqual(["u1", "u2", "u3"]);
		// A cursor makes no sense there.
		expect((await find(w, "&tier=upstream&cursor=abc")).status).toBe(400);
	});
});

describe("search filters", () => {
	it("after:, before:, with: and is:sent / is:received on the index tier, Proton's scan included", async () => {
		const acc = await account(`${unique()}@filters.test`);
		const proton = await account(`${unique()}@proton.test`, { provider: "proton" });
		const w = unique();
		const day = (d: string) => Date.parse(`${d}T12:00:00Z`);
		await message(acc, "a1", day("2026-03-01"), { subject: `${w} one`, from: "Ann Lee <ann@x.test>", to: "me@x.test" });
		await message(acc, "a2", day("2026-03-02"), { subject: `${w} two`, from: "me@x.test", to: "ann@x.test", labels: ["SENT"] });
		await message(acc, "a3", day("2026-03-03"), { subject: `${w} three`, from: "Bob <bob@x.test>", to: "me@x.test" });
		const enc = async (s: string) => `enc:${await encryptString(env.TOKEN_ENC_KEY, s)}`;
		await message(proton, "p1", day("2026-03-04"), { subject: await enc(`${w} four`), from: await enc("ann@x.test"), to: await enc("me@x.test") });
		expect(await ids(`${w} with:ann@x.test`)).toEqual(["p1", "a2", "a1"]);
		expect(await ids(`with:ann@x.test with:${w}`)).toEqual([]);
		expect(await ids(`${w} with:"ann lee"`)).toEqual(["a1"]);
		expect(await ids(`${w} is:sent`)).toEqual(["a2"]);
		expect(await ids(`${w} is:received`)).toEqual(["p1", "a3", "a1"]);
		expect(await ids(`${w} after:2026-03-02 before:2026-03-04`)).toEqual(["a3", "a2"]);
		// a draft is the person's own, not something received
		await message(acc, "a4", day("2026-03-05"), { subject: `${w} five`, from: "me@x.test", to: "ann@x.test", labels: ["DRAFT"] });
		expect(await ids(`${w} is:received`)).toEqual(["p1", "a3", "a1"]);
		expect((await find(`${w} five`)).data.items[0].fromMe).toBe(true);
		// the lists say which rows are drafts or sent, so the phone's cache knows it too
		const list = (await (await SELF.fetch(`${BASE}/api/messages?account=${acc}&label=DRAFT`, { headers: OWNER })).json()) as any;
		expect(list.items.map((m: any) => m.labels)).toEqual([["DRAFT"]]);
		// an account filter of any length (D1 refuses LIKE patterns over 50 bytes)
		expect((await find(`${w} in:${"a".repeat(80)}`)).status).toBe(200);
		// an account alone, without words: its mail, newest first; nothing at all finds nothing
		expect(await ids("", `&container=${acc}`)).toEqual(["a4", "a3", "a2", "a1"]);
		expect((await find("")).data.items).toEqual([]);
		// filters only, no words: newest first
		expect(await ids(`after:2026-03-03 before:2026-03-05`, `&container=${acc}`)).toEqual(["a3"]);
	});
});

const fake = (path: string, body?: unknown) =>
	env.AI.fetch(`https://ai${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const agentSearch = (body: object, auth: Record<string, string> = OWNER) =>
	SELF.fetch(`${BASE}/api/search/agent`, { method: "POST", headers: { "content-type": "application/json", ...auth }, body: JSON.stringify(body) });

describe("POST /api/search/agent", () => {
	it("finds mail through the same adapter, knows the senders, and reads a domain account's body", async () => {
		const acc = await account(`${unique()}.test`, { provider: "domain" });
		const w = unique();
		await message(acc, "d1", Date.now() - 1000, { subject: `Invoice ${w}`, from: `Zed Q${w} <zed@${w}.test>`, snippet: "see inside" });
		await env.IMAGES.put(`mail/${acc}/d1.eml`, "Subject: Invoice\r\nContent-Type: text/plain\r\n\r\nThe total is 42 euro.\r\n");
		await fake("/reset", {});
		await fake("/script", [
			{ toolCalls: [{ name: "find_person", arguments: { name: `Q${w}` } }] },
			{ toolCalls: [{ name: "search", arguments: { keywords: ["invoice"], person: `zed@${w}.test` } }] },
			{ toolCalls: [{ name: "read", arguments: { refs: ["m1"] } }] },
			{ toolCalls: [{ name: "done", arguments: { results: [{ ref: "m1", highlights: ["42 euro"] }] } }] },
		]);
		const res = await agentSearch({ q: "how much was the invoice" });
		expect(res.status).toBe(200);
		const out = (await res.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
		expect(out.at(-1)).toMatchObject({ type: "result", items: [{ preview: "The total is 42 euro.", highlights: [[13, 20]], written: false, item: { id: `${acc}:d1`, app: "mail" } }] });
		const steps = (await (await fake("/steps")).json()) as any[];
		const answered = steps.at(-1).messages.filter((m: any) => m.role === "tool").map((m: any) => m.content);
		expect(answered[0]).toContain(`zed@${w}.test`);
		expect(answered[2]).toContain("The total is 42 euro.");
	});

	it("is for people who may read mail, like translate, and shows them their own accounts only", async () => {
		expect((await agentSearch({ q: "x" }, {})).status).toBe(401);
		const admin = async (path: string, body: object) => {
			const r = await SELF.fetch(`${BASE}/api/${path}`, { method: "POST", headers: { "content-type": "application/json", ...OWNER }, body: JSON.stringify(body) });
			expect(r.status).toBe(200);
			return r.json<{ authUserId: number; key: string }>();
		};
		const w = unique();
		const [mine, other] = [await account(`${unique()}@mine.test`, { provider: "domain" }), await account(`${unique()}@other.test`, { provider: "domain" })];
		await message(mine, "own", Date.now() - 2000, { subject: `gate ${w}` });
		await message(other, "not", Date.now() - 1000, { subject: `gate ${w}` });
		const member = async (name: string, scopes: string[], accounts: number[]) => ({ authorization: `Bearer ${fakeAccessToken((await admin("members", { username: name, scopes, accounts })).authUserId)}` });
		expect((await agentSearch({ q: "x" }, await member("agent-search-sender", ["send"], [mine]))).status).toBe(403);
		expect((await agentSearch({ q: "x" }, { authorization: `Bearer ${(await admin("keys", { name: "Search bot", scopes: ["read"] })).key}` })).status).toBe(403);
		await fake("/reset", {});
		const res = await agentSearch({ q: `gate ${w}` }, await member("agent-search-reader", ["read"], [mine]));
		expect(res.status).toBe(200);
		const out = (await res.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
		expect(out.at(-1).items.map((h: any) => h.item.data.id)).toEqual(["own"]);
	});
});
