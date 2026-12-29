import { env, SELF } from "cloudflare:test";
import { exports } from "cloudflare:workers";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import type { McpServiceMethods } from "@coco/worker-kit";
import { describe, expect, it } from "vitest";
import type { AppEnv } from "../src/lib";
import { getPerson } from "../src/people";
import { ALICE, BASE, MALLORY, OWNER, unique } from "./helpers";

const post = (body: unknown, headers: Record<string, string> = { authorization: `Bearer ${fakeApiKey(OWNER)}` }) =>
	SELF.fetch(`${BASE}/mcp`, { method: "POST", headers: { "content-type": "application/json", ...headers }, body: typeof body === "string" ? body : JSON.stringify(body) });
const service = exports.McpService as unknown as McpServiceMethods;

/** Calls a tool as Coco Assistant does; what it answered, or the text of its error. */
async function use(name: string, args: object = {}, userId = OWNER): Promise<any> {
	const { result } = (await service.answer(userId, { jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } })) as any;
	const { text } = result.content[0];
	return result.isError ? text : JSON.parse(text);
}

describe("/mcp", () => {
	it("needs a key in the header, of a user with the app", async () => {
		const ping = { jsonrpc: "2.0", id: 1, method: "ping" };
		expect((await post(ping, {})).status).toBe(401);
		expect((await post(ping, { cookie: "coco_at=test-token-1" })).status).toBe(401);
		expect((await post(ping, { authorization: "Bearer ck_wrong" })).status).toBe(401);
		expect((await post(ping, { authorization: `Bearer ${fakeApiKey(MALLORY)}` })).status).toBe(403);
		expect(await (await post(ping)).json()).toEqual({ jsonrpc: "2.0", id: 1, result: {} });
	});

	it("shakes hands, lists its tools and answers what it can't read", async () => {
		const hello = await (await post({ jsonrpc: "2.0", id: "a", method: "initialize", params: { protocolVersion: "2025-06-18" } })).json<any>();
		expect(hello).toMatchObject({ id: "a", result: { protocolVersion: "2025-06-18", serverInfo: { name: "coco-birthday" } } });
		expect((await post({ jsonrpc: "2.0", method: "notifications/initialized" })).status).toBe(202);
		const { result } = await (await post({ jsonrpc: "2.0", id: 2, method: "tools/list" })).json<any>();
		expect(result.tools.map((t: any) => [t.name, t.annotations.readOnlyHint])).toEqual([["list_people", true], ["add_person", false], ["add_to_person", false], ["update_person", false]]);
		expect((await (await post({ jsonrpc: "2.0", id: 3, method: "nope" })).json<any>()).error.code).toBe(-32601);
		expect((await (await post({ jsonrpc: "2.0", id: 3, method: "tools/call", params: { name: "constructor" } })).json<any>()).error.code).toBe(-32602);
		expect((await post("{")).status).toBe(400);
		expect((await SELF.fetch(`${BASE}/mcp`, { headers: { authorization: `Bearer ${fakeApiKey(OWNER)}` } })).status).toBe(405);
	});
});

describe("the tools", () => {
	it("add, find and change a person, and keep what isn't named", async () => {
		const name = `Mcp ${unique()}`;
		const added = await use("add_person", { name, notes: "likes tea", events: [{ kind: "birthday", calendar: "jalali", month: 4, day: 23, year: 1369 }] });
		expect(added).toMatchObject({ name, starred: false, events: [{ kind: "birthday", calendar: "jalali", daysAway: expect.any(Number) }] });
		await env.DB.prepare("UPDATE birthday_people SET contact_key = 'k-mcp' WHERE id = ?").bind(added.id).run();

		await use("update_person", { id: added.id, presents: ["A scarf"], starred: true });
		expect(await getPerson(env as unknown as AppEnv, OWNER, added.id)).toMatchObject({
			name, notes: "likes tea", presents: ["A scarf"], starred: true, contactKey: "k-mcp", events: [{ month: 4, day: 23, year: 1369 }],
		});

		const found = await use("list_people", { name: name.toUpperCase() });
		expect(found.people.map((p: any) => p.id)).toEqual([added.id]);
		const away = found.people[0].events[0].daysAway;
		expect((await use("list_people", { name, days: away })).people).toHaveLength(1);
		if (away > 0) expect((await use("list_people", { name, days: away - 1 })).people).toHaveLength(0);
	});

	it("add to a person without losing anything", async () => {
		const { id } = await use("add_person", { name: `More ${unique()}`, notes: "likes tea", presents: ["A scarf"], events: [{ kind: "birthday", month: 5, day: 1, year: 1990 }] });
		await use("add_to_person", { id, presents: ["A book", "A scarf"] });
		await use("add_to_person", { id, notes: "and coffee", events: [{ kind: "anniversary", month: 6, day: 2 }] });
		const whole = { notes: "likes tea\nand coffee", presents: ["A scarf", "A book"], events: [{ kind: "birthday", year: 1990 }, { kind: "anniversary", month: 6, day: 2 }] };
		expect(await getPerson(env as unknown as AppEnv, OWNER, id)).toMatchObject(whole);

		expect(await use("add_to_person", { id, presents: "A hat" })).toMatch(/presents must list/);
		expect(await use("add_to_person", { id, events: [{ kind: "birthday", month: 5, day: 1 }] })).toMatch(/listed twice/);
		expect(await use("add_to_person", { id, presents: ["A hat"] }, ALICE)).toBe("No such person");
		expect(await getPerson(env as unknown as AppEnv, OWNER, id)).toMatchObject(whole);
	});

	it("say what is wrong", async () => {
		expect(await use("add_person", { name: "X", events: [{ kind: "birthday", month: 13, day: 1 }] })).toMatch(/real date/);
		expect(await use("add_person", { name: "X", birthday: "1 May" })).toBe("add_person has no argument birthday");
		expect(await use("update_person", { id: "nobody" })).toBe("No such person");
	});

	it("reach only the user's own people, and nobody without the app", async () => {
		const name = `Mine ${unique()}`;
		const { id } = await use("add_person", { name, events: [{ kind: "birthday", month: 5, day: 1 }] });
		expect((await use("list_people", { name }, ALICE)).people).toEqual([]);
		expect(await use("update_person", { id, name: "Taken" }, ALICE)).toBe("No such person");
		for (const user of [MALLORY, 999]) expect((await service.answer(user, { jsonrpc: "2.0", id: 1, method: "tools/list" }))!.error).toBeDefined();
	});
});
