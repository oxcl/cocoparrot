import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { parse } from "@coco/items";
import { OWNER_ID } from "../src/auth";
import { searchAdapter } from "../src/search";

import { BASE, createAgent, device, json, login, pair, v1 } from "./helpers";

let seq = 0;
const unique = () => `q${Date.now()}x${++seq}`;

async function phoneWithLine(subId = 1) {
	const token = await pair("Search phone");
	const l = await device(token, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId, slot: 0 }] }) });
	const { lines } = await l.json<{ lines: { id: number }[] }>();
	return { token, lineId: lines[0].id };
}
async function upload(token: string, messages: object[]) {
	const res = await device(token, "/messages", { method: "POST", body: JSON.stringify({ messages }) });
	expect(res.status).toBe(200);
}
const msg = (localId: number, address: string, body: string, date: number, extra: object = {}) => ({
	localId,
	subId: 1,
	address,
	body,
	type: 1,
	date,
	read: true,
	...extra,
});
async function agentFor(lineIds: number[]) {
	return createAgent(await login(), lineIds.map((line) => ({ line, read: true })));
}
const find = (auth: string, q: string, extra = "") => v1(auth, `/search?q=${encodeURIComponent(q)}${extra}`);

describe("GET /api/v1/search", () => {
	it("matches every term in any order, ignoring case, accents and letter variants", async () => {
		const a = await phoneWithLine();
		const w = unique();
		const t = Date.now() - 100_000;
		await upload(a.token, [
			msg(1, "+15550101", `Café meeting ${w} at noon`, t),
			msg(2, "+15550102", `Meeting moved ${w}`, t + 1),
			msg(3, "+15550103", `علي گفت کد ۴۴۸۸ است ${w}`, t + 2),
			msg(4, "+15550104", `unrelated ${w}`, t + 3),
		]);
		const agent = await agentFor([a.lineId]);
		const ids = async (q: string) => (await find(agent, q)).data.items.map((i: any) => i.id.split(":")[1]);
		expect(await ids(`CAFE ${w}`)).toEqual(["1"]);
		expect(await ids(`${w} meeting`)).toEqual(["2", "1"]); // newest first
		expect(await ids(`علی ${w}`)).toEqual(["3"]);
		expect(await ids(`4488 ${w}`)).toEqual(["3"]);
		expect(await ids(`nothing-like-this ${w}`)).toEqual([]);
	});

	it("finds a sender however the number is written", async () => {
		const a = await phoneWithLine();
		const w = unique();
		await upload(a.token, [msg(1, "+1 (555) 987-6543", `hello ${w}`, Date.now() - 1000), msg(2, "AMAZON", `otp ${w}`, Date.now() - 500)]);
		const agent = await agentFor([a.lineId]);
		for (const q of ["5559876543", "987-6543", "(555) 987", "+15559876543"]) {
			expect((await find(agent, `${q} ${w}`)).data.items.map((i: any) => i.title), q).toEqual(["+1 (555) 987-6543"]);
		}
		expect((await find(agent, `amazon ${w}`)).data.items).toHaveLength(1);
	});

	it("pages are append-only: no gaps, no repeats, even with equal dates", async () => {
		const a = await phoneWithLine();
		const w = unique();
		const t = Date.now() - 1_000_000;
		// 75 hits, many sharing a date.
		await upload(a.token, Array.from({ length: 75 }, (_, i) => msg(i + 1, "+15550200", `page test ${w} #${i}`, t + Math.floor(i / 7))));
		const agent = await agentFor([a.lineId]);
		const seen: string[] = [];
		let cursor: string | null = null;
		let pages = 0;
		do {
			const { data } = await find(agent, w, `&limit=30${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`);
			seen.push(...data.items.map((i: any) => i.id));
			cursor = data.next;
			pages++;
		} while (cursor && pages < 10);
		expect(pages).toBe(3);
		expect(new Set(seen).size).toBe(75);
		expect(seen).toHaveLength(75);
	});

	it("only searches lines the caller can read, and never spam or trash", async () => {
		const a = await phoneWithLine(1);
		const b = await phoneWithLine(2);
		const w = unique();
		await upload(a.token, [msg(1, "+15550301", `secret ${w}`, Date.now() - 900), msg(2, "+15550302", `spammy ${w}`, Date.now() - 800)]);
		await upload(b.token, [{ ...msg(1, "+15550303", `other line ${w}`, Date.now() - 700), subId: 2 }]);
		const cookie = await login();
		await SELF.fetch(`${BASE}/api/v1/conversations/${a.lineId}/15550302/spam`, { method: "POST", headers: { ...json, cookie }, body: JSON.stringify({ spam: true }) });
		const agentA = await agentFor([a.lineId]);
		expect((await find(agentA, w)).data.items.map((i: any) => i.snippet)).toEqual([`secret ${w}`]);
		expect((await find(agentA, w, `&container=${b.lineId}`)).status).toBe(404);
		expect((await find(agentA, w, `&container=${a.lineId}`)).data.items).toHaveLength(1);
		const agentB = await agentFor([b.lineId]);
		expect((await find(agentB, w)).data.items.map((i: any) => i.snippet)).toEqual([`other line ${w}`]);
	});

	it("answers the shared contract: CocoItems, the query, the tier", async () => {
		const a = await phoneWithLine();
		const w = unique();
		const date = Date.now() - 100;
		await upload(a.token, [msg(5, "+1 (555) 010-4242", `Résumé ${w}`, date, { read: false })]);
		const cookie = await login();
		const { status, data } = await find(cookie, `resume ${w}`);
		expect(status).toBe(200);
		const deviceId = (await env.DB.prepare("SELECT device_id FROM messenger_messages WHERE body = ?").bind(`Résumé ${w}`).first<{ device_id: string }>())!.device_id;
		expect(data).toEqual({
			q: `resume ${w}`,
			tier: "index",
			next: null,
			items: [
				{
					app: "sms",
					id: `${deviceId}:5`,
					container: String(a.lineId),
					containerName: "SIM 1",
					thread: `${a.lineId}:5550104242`,
					date,
					title: "+1 (555) 010-4242",
					who: "+1 (555) 010-4242",
					snippet: `Résumé ${w}`,
					unread: true,
					fromMe: false,
					data: { lineId: a.lineId, addressKey: "5550104242", address: "+1 (555) 010-4242", body: `Résumé ${w}`, deviceId, localId: 5, type: 1 },
				},
			],
		});
		// The read mark moves: no longer unread, and is:unread leaves it out.
		await SELF.fetch(`${BASE}/api/v1/conversations/${a.lineId}/5550104242/state`, { method: "POST", headers: { ...json, cookie }, body: JSON.stringify({ read: true }) });
		expect((await find(cookie, `resume ${w}`)).data.items[0].unread).toBe(false);
		expect((await find(cookie, `resume ${w} is:unread`)).data.items).toEqual([]);
		// Messenger has no upstream: that tier answers nothing.
		expect((await find(cookie, `resume ${w}`, "&tier=upstream")).data).toEqual({ q: `resume ${w}`, tier: "upstream", items: [], next: null });
	});

	it("from:, to: and in: filter by the other party, the direction and the line name", async () => {
		const a = await phoneWithLine();
		const w = unique();
		const t = Date.now() - 10_000;
		await upload(a.token, [
			msg(1, "+1 (555) 777-1000", `hi ${w}`, t),
			msg(2, "+1 (555) 777-1000", `back ${w}`, t + 1, { type: 2 }),
			msg(3, "Bank", `code ${w}`, t + 2),
		]);
		const cookie = await login();
		await v1(cookie, `/lines/${a.lineId}`, { method: "PATCH", body: { label: "Wörk Line" } });
		const ids = async (q: string) => (await find(cookie, `${q} ${w}`)).data.items.map((i: any) => i.id.split(":")[1]);
		expect(await ids("from:5557771000")).toEqual(["1"]);
		expect(await ids("from:bank")).toEqual(["3"]);
		expect(await ids("to:777-1000")).toEqual(["2"]);
		expect(await ids("in:work")).toEqual(["3", "2", "1"]);
		expect(await ids("in:home")).toEqual([]);
		expect((await find(cookie, `in:work ${w}`)).data.items[0].containerName).toBe("Wörk Line");
	});

	it("the conversation list's q uses the same syntax and folding", async () => {
		const a = await phoneWithLine();
		const w = unique();
		await upload(a.token, [msg(1, "+15550501", `كتاب ${w}`, Date.now() - 2000), msg(2, "+15550502", `other ${w}`, Date.now() - 1000)]);
		const cookie = await login();
		const convs = async (q: string) => (await v1(cookie, `/conversations?view=all&q=${encodeURIComponent(q)}`)).data.items.map((c: any) => c.addressKey);
		expect(await convs(`کتاب ${w}`)).toEqual(["15550501"]);
		expect(await convs(`from:5550502 ${w}`)).toEqual(["15550502"]);
	});

	it("an empty query returns nothing; a bad cursor is a 400", async () => {
		const a = await phoneWithLine();
		const agent = await agentFor([a.lineId]);
		expect((await find(agent, "   ")).data).toMatchObject({ items: [], next: null });
		expect((await find(agent, "x", "&cursor=nope")).status).toBe(400);
		expect((await find(agent, "x", "&limit=0")).status).toBe(400);
		expect((await find(agent, "x", "&tier=device")).status).toBe(400);
	});

	it("a line alone, without words, lists its messages newest first", async () => {
		const [a, b] = [await phoneWithLine(), await phoneWithLine()];
		await upload(a.token, [msg(1, "+15550401", "older", 1000), msg(2, "+15550402", "newer", 2000)]);
		await upload(b.token, [msg(1, "+15550403", "elsewhere", 3000)]);
		const agent = await agentFor([a.lineId, b.lineId]);
		const { data } = await find(agent, "", `&container=${a.lineId}`);
		expect(data.items.map((i: any) => i.snippet)).toEqual(["newer", "older"]);
	});
});

describe("search filters", () => {
	it("after:, before: (in the caller's time zone), with: and is:sent / is:received", async () => {
		const a = await phoneWithLine();
		const w = unique();
		await upload(a.token, [
			msg(1, "+15550301", `one ${w}`, Date.parse("2026-02-28T21:00:00Z")),
			msg(2, "+15550301", `two ${w}`, Date.parse("2026-03-01T12:00:00Z"), { type: 2 }),
			msg(3, "+15550302", `three ${w}`, Date.parse("2026-03-02T00:00:00Z")),
		]);
		const agent = await agentFor([a.lineId]);
		const ids = async (q: string, extra = "") => (await find(agent, q, extra)).data.items.map((i: any) => i.id.split(":")[1]);
		expect(await ids(`${w} after:2026-03-01`)).toEqual(["3", "2"]);
		expect(await ids(`${w} after:2026-03-01`, "&tz=Asia/Tehran")).toEqual(["3", "2", "1"]); // 00:30 on 1 March there
		expect(await ids(`${w} before:2026-03-02`)).toEqual(["2", "1"]);
		expect(await ids(`${w} is:sent`)).toEqual(["2"]);
		expect(await ids(`${w} is:received`)).toEqual(["3", "1"]);
		expect(await ids(`${w} with:+15550301`)).toEqual(["2", "1"]);
		expect(await ids(`with:"+1 (555) 030-2"`)).toContain("3"); // filters only: no words needed
		expect((await find(agent, `${w} after:2026-01-01`, "&tz=Nowhere")).status).toBe(400);
	});

	it("takes words and contacts of any length (D1 refuses LIKE patterns over 50 bytes)", async () => {
		const a = await phoneWithLine();
		const w = unique();
		const phrase = "پرواز استانبول هفته آینده صحبت کردیم و قرار شد بلیت بگیریم";
		await upload(a.token, [msg(1, "+15550351", `${phrase} 100% ${w}`, Date.now() - 1000)]);
		const agent = await agentFor([a.lineId]);
		const long = `${"a".repeat(60)}@example.com`;
		expect((await find(agent, `"${phrase} 100%" ${w}`)).data.items).toHaveLength(1);
		expect((await find(agent, `"${phrase} 100_" ${w}`)).data.items).toEqual([]);
		for (const q of [`with:${long}`, `from:${long}`, `to:${long}`]) expect(await find(agent, q), q).toMatchObject({ status: 200, data: { items: [] } });
		expect((await v1(await login(), `/conversations?view=all&q=${encodeURIComponent(phrase)}`)).status).toBe(200);
	});

	it("matches a contact's nationally written number against the international one", async () => {
		const a = await phoneWithLine();
		const w = unique();
		await upload(a.token, [msg(1, "+33612345678", `salut ${w}`, Date.now() - 1000)]);
		const agent = await agentFor([a.lineId]);
		for (const q of ["with:0612345678", 'from:"06 12 34 56 78"', "with:0033612345678", "with:+33612345678"])
			expect((await find(agent, `${q} ${w}`)).data.items, q).toHaveLength(1);
		expect((await find(agent, `with:0712345678 ${w}`)).data.items).toEqual([]);
	});
});

const fake = (path: string, body?: unknown) =>
	env.AI!.fetch(`https://ai${path}`, body === undefined ? undefined : { method: "POST", body: JSON.stringify(body) });
const agentSearch = (auth: string, body: object) =>
	SELF.fetch(`${BASE}/api/v1/search/agent`, { method: "POST", headers: { ...json, authorization: `Bearer ${auth}` }, body: JSON.stringify(body) });
const ndjson = async (res: Response) => (await res.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));

describe("POST /api/v1/search/agent", () => {
	it("costs few database calls however many variants it searches (a Worker may only make so many)", async () => {
		const { token, lineId } = await phoneWithLine();
		const [a, b] = [unique(), unique()];
		await upload(token, [msg(1, "+15550900", a, 1000), msg(2, "+15550901", b, 2000)]);
		const calls = { prepare: 0, batch: 0 };
		const DB = {
			prepare: (sql: string) => (calls.prepare++, env.DB.prepare(sql)),
			batch: (statements: D1PreparedStatement[]) => (calls.batch++, env.DB.batch(statements)),
		};
		const c = { env: { ...env, DB }, var: { p: { user: { id: OWNER_ID, feedSince: 0 }, grants: null } } };
		const pages = await searchAdapter.indexAll([a, b, "nothing-like-this", a].map((q) => parse(q)), { c: c as never, limit: 50, container: String(lineId), tz: "UTC" });
		expect(pages.map((x) => x.items.map((i) => i.snippet))).toEqual([[a], [b], [], [a]]);
		expect(calls).toEqual({ prepare: 1 + pages.length, batch: 1 }); // the lines, and every variant in one batch
	});

	it("searches only the caller's lines, reads around a hit and answers real items", async () => {
		const mine = await phoneWithLine(1);
		const other = await phoneWithLine(1);
		const w = unique();
		const t = Date.now() - 50_000;
		await upload(mine.token, [msg(1, "+15550401", `what time is dinner ${w}`, t), msg(2, "+15550401", "at eight", t + 1, { type: 2 })]);
		await upload(other.token, [msg(9, "+15550402", `dinner is secret ${w}`, t)]);
		const agent = await agentFor([mine.lineId]);
		await fake("/reset", {});
		await fake("/script", [
			{ toolCalls: [{ name: "search", arguments: { keywords: [w] } }] },
			{ toolCalls: [{ name: "read", arguments: { refs: ["m1"] } }] },
			{ toolCalls: [{ name: "show_results", arguments: { results: [{ ref: "m1", preview: "at eight", highlights: ["eight"] }, { ref: "m2" }] } }] },
			{ toolCalls: [{ name: "done", arguments: {} }] },
		]);
		const out = await ndjson(await agentSearch(agent, { q: "when is dinner", tz: "Europe/Berlin" }));
		expect(out.map((l) => l.type)).toEqual(["progress", "progress", "found", "result"]);
		// "at eight" is the neighbouring message, not the found one, so it isn't shown as its words
		expect(out[3].items).toEqual([expect.objectContaining({ preview: "at eight", highlights: [[3, 8]], written: true })]);
		expect(out[2].items[0].item.id).toMatch(/:1$/);
		const steps = (await (await fake("/steps")).json()) as any[];
		const answered = steps.at(-1).messages.filter((m: any) => m.role === "tool").map((m: any) => m.content);
		expect(answered[0]).toContain("1 found");
		expect(answered[0]).not.toContain("secret");
		expect(answered[1]).toContain(`>> m1, the found one: what time is dinner`);
		expect(answered[1]).toContain("me: at eight");
		expect(answered[2]).toContain("Shown to the person: m1. These are not refs of found messages: m2");
		expect(steps[0]).toMatchObject({ userId: expect.any(Number), feature: "search" });
	});

	it("needs a signed-in caller, a line they may read, and a request", async () => {
		const a = await phoneWithLine();
		const b = await phoneWithLine();
		const agent = await agentFor([a.lineId]);
		expect((await agentSearch("nope", { q: "x" })).status).toBe(401);
		expect((await agentSearch(agent, { q: "x", container: String(b.lineId) })).status).toBe(404);
		expect((await agentSearch(agent, {})).status).toBe(400);
	});
});

it("the fake model on its own searches the words and shows what it finds", async () => {
	const a = await phoneWithLine();
	const w = unique();
	await upload(a.token, [msg(1, "+15550501", `parcel ${w}`, Date.now() - 1000)]);
	await fake("/reset", {});
	const out = await ndjson(await agentSearch(await agentFor([a.lineId]), { q: `${w} from:"+1 555 050 1"` }));
	expect(out.at(-1)).toMatchObject({ type: "result", items: [{ preview: `parcel ${w}` }] });
});
