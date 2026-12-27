import { env } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";
import { deliver, endPush, hubFor, keepContainers, parsePushRegistration, type PushTarget } from "../src/index";
import { capturePushes, pushToken } from "../src/testing";

afterEach(() => void vi.restoreAllMocks());

const target = (id: string, transport: PushTarget["transport"], token: string | null = null): PushTarget => ({ id, sessionId: `${id}-session`, transport, token });
const waiting = async (id: string) => {
	const res = await hubFor(env, id).fetch("https://push-hub/", { headers: { upgrade: "websocket", "x-coco-session": `${id}-session` } });
	const got: unknown[] = [];
	res.webSocket!.addEventListener("message", (e) => {
		got.push(JSON.parse(String(e.data)).data);
	});
	res.webSocket!.accept();
	await new Promise((r) => setTimeout(r, 30));
	return got;
};

describe("registration", () => {
	it("accepts each transport with exactly what it needs", () => {
		expect(parsePushRegistration({ transport: "unified", token: pushToken("a") })).toEqual({ transport: "unified", token: pushToken("a") });
		expect(parsePushRegistration({ transport: "socket" })).toEqual({ transport: "socket", token: null });
		expect(parsePushRegistration({ transport: "none" })).toEqual({ transport: "none", token: null });
	});

	it("refuses everything else with a 400", () => {
		for (const bad of [
			undefined,
			null,
			"socket",
			[],
			{},
			{ transport: "pigeon" },
			{ transport: "toString" },
			{ transport: "fcm", token: "a-token-of-google" },
			{ transport: "unified" },
			{ transport: "unified", token: "nowhere" },
			{ transport: "unified", token: pushToken("x".repeat(2000)) },
			{ transport: "unified", token: 12345678 },
			{ transport: "socket", token: pushToken() },
			{ transport: "none", token: pushToken() },
		]) {
			expect(() => parsePushRegistration(bad), JSON.stringify(bad)).toThrow(expect.objectContaining({ status: 400 }));
		}
	});
});

describe("deliver", () => {
	it("uses each phone's own transport, says how each send went and which registrations are gone", async () => {
		vi.spyOn(console, "error").mockImplementation(() => {});
		await capturePushes(async (pushes) => {
			const [good, dead, busy] = ["good", "gone-1", "busy-1"].map((name) => target(name, "unified", pushToken(name)));
			const data = { kind: "sync", app: "sms" };
			const results: Record<string, boolean> = {};
			const gone = await deliver(env, [good, dead, busy, target("d4", "socket"), target("d5", "none")], data, (to, r) => void (results[to.id] = r.ok));
			expect(gone).toEqual([dead]);
			expect(results).toEqual({ good: true, "gone-1": false, "busy-1": false, d4: true });
			expect(pushes).toEqual([{ token: good.token, data }]);
			expect(await waiting("d4")).toEqual([data]);
			expect(await waiting("d5")).toEqual([]);
		});
	});

	it("a socket phone's waiting items can be listed and discarded by their ids", async () => {
		const phone = target("d13", "socket");
		for (const id of ["a", "b"]) await deliver(env, [phone], { kind: "item", id });
		await deliver(env, [phone], { kind: "notice", id: "a" });
		const hub = hubFor(env, "d13");
		expect(await hub.waiting(phone.sessionId)).toEqual(["a", "b"]);
		await hub.discard(phone.sessionId, ["a"]);
		expect(await waiting("d13")).toEqual([{ kind: "item", id: "b" }, { kind: "notice", id: "a" }]);
	});

	it("reports whether a socket phone got it now or gets it when it connects", async () => {
		const phone = target("d-away", "socket");
		const results: unknown[] = [];
		const report = (_: unknown, r: unknown) => void results.push(r);
		await deliver(env, [phone], { kind: "sync" }, report);
		await waiting("d-away");
		await deliver(env, [phone], { kind: "notice" }, report);
		expect(results).toEqual([{ ok: true, waiting: true }, { ok: true, waiting: false }]);
	});

	it("keepContainers empties a socket phone's queue of other containers and does nothing for the others", async () => {
		const phone = target("d10", "socket");
		for (const container of ["1", "2"]) await deliver(env, [phone], { kind: "item", container });
		await keepContainers(env, phone, ["2"]);
		expect(await waiting("d10")).toEqual([{ kind: "item", container: "2" }]);
		await keepContainers(env, target("d11", "unified", pushToken()), []);
		await keepContainers(env, target("d12", "none"), []);
	});

	it("endPush empties a socket phone's queue and does nothing for the others", async () => {
		await deliver(env, [target("d7", "socket")], { kind: "sync" });
		await endPush(env, target("d7", "socket"));
		expect(await waiting("d7")).toEqual([]);
		await endPush(env, target("d8", "unified", pushToken()));
		await endPush(env, target("d9", "none"));
	});
});
