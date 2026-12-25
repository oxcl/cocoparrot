import { env, evictDurableObject, runInDurableObject, SELF } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import { changed, CLOSE_ENDED, endLive, TRUSTED_MS, type LiveHub } from "../src/index";

let seq = 0;
const someone = () => ++seq;
const hub = (user: number) => env.LIVE_HUB.get(env.LIVE_HUB.idFromName(String(user)));

async function open(user: number, session = "s1", headers: Record<string, string> = {}) {
	const res = await SELF.fetch(`https://live.test/${user}/${session}`, { headers: { upgrade: "websocket", ...headers } });
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const got: string[] = [];
	let closed: number | null = null;
	ws.addEventListener("message", (e) => void got.push(String(e.data)));
	ws.addEventListener("close", (e) => void (closed = e.code));
	ws.accept();
	await vi.waitFor(() => expect(got).toHaveLength(1));
	return { got, closed: () => closed, ping: () => ws.send("ping"), hello: JSON.parse(got[0]) as { rev: number }, said: () => got.slice(1).map((g) => JSON.parse(g)) };
}

/** Gives the hub a Coco Auth that knows every sign-in but those called "ended…". */
const withAuth = (user: number, liveCredentials = vi.fn(async ({ sessionIds = [] }: { sessionIds?: string[] }) => ({ sessionIds: sessionIds.filter((s) => !s.startsWith("ended")) }))) =>
	runInDurableObject(hub(user), (h: LiveHub) => {
		(h as unknown as { env: object }).env = { AUTH: { liveCredentials } };
		return liveCredentials;
	});

describe("live updates", () => {
	it("tells every open screen of that person, and nobody else", async () => {
		const [me, other] = [someone(), someone()];
		const [web, phone, stranger] = [await open(me, "web"), await open(me, "phone"), await open(other)];
		await changed(env, [me, me], ["lists"]);
		await vi.waitFor(() => expect(web.said()).toHaveLength(1));
		await vi.waitFor(() => expect(phone.said()).toEqual(web.said()));
		expect(web.said()[0]).toMatchObject({ after: 0, topics: ["lists"] });
		expect(stranger.said()).toEqual([]);
	});

	it("numbers changes so that a screen sees what it missed", async () => {
		const me = someone();
		await changed(env, [me]);
		const web = await open(me);
		expect(web.hello.rev).toBeGreaterThan(Date.now() - 10_000);
		await Promise.all([changed(env, [me]), changed(env, [me])]);
		await vi.waitFor(() => expect(web.said()).toHaveLength(2));
		const [a, b] = web.said();
		expect(a.after).toBe(web.hello.rev);
		expect(a.rev).toBeGreaterThan(a.after);
		expect(b.after).toBe(a.rev);
		expect((await open(me)).hello.rev).toBe(b.rev);
	});

	it("answers the pings of open sockets with the latest change, also after hibernating", async () => {
		const me = someone();
		const web = await open(me);
		web.ping();
		await vi.waitFor(() => expect(web.got[1]).toBe("pong:0"));
		await changed(env, [me]);
		await vi.waitFor(() => expect(web.got).toHaveLength(3));
		const { rev } = JSON.parse(web.got[2]);
		web.ping();
		await vi.waitFor(() => expect(web.got[3]).toBe(`pong:${rev}`));
		await evictDurableObject(hub(me));
		web.ping();
		await vi.waitFor(() => expect(web.got[4]).toBe(`pong:${rev}`));
		// Still asleep: the ping was answered without it.
		await expect(evictDurableObject(hub(me))).rejects.toThrow("not currently running");
		await changed(env, [me]);
		await vi.waitFor(() => expect(web.got).toHaveLength(6));
		expect(JSON.parse(web.got[5]).after).toBe(rev);
		web.ping();
		await vi.waitFor(() => expect(web.got[6]).toBe(`pong:${JSON.parse(web.got[5]).rev}`));
	});

	it("closes the screens of a sign-in that ended", async () => {
		const me = someone();
		const [gone, here] = [await open(me, "gone"), await open(me, "here")];
		await endLive(env, me, "gone");
		await vi.waitFor(() => expect(gone.closed()).toBe(CLOSE_ENDED));
		await changed(env, [me]);
		await vi.waitFor(() => expect(here.said()).toHaveLength(1));
		expect(gone.said()).toEqual([]);
		await endLive(env, me);
		await vi.waitFor(() => expect(here.closed()).toBe(CLOSE_ENDED));
	});

	it("asks Coco Auth now and then whether the sign-ins still hold", async () => {
		const me = someone();
		const [ended, alive] = [await open(me, "ended"), await open(me, "alive")];
		const asked = await withAuth(me);
		await changed(env, [me]);
		await vi.waitFor(() => expect(ended.said()).toHaveLength(1));
		expect(asked).not.toHaveBeenCalled();
		await runInDurableObject(hub(me), (_h, state) => {
			for (const ws of state.getWebSockets()) ws.serializeAttachment({ ...ws.deserializeAttachment(), checkedAt: Date.now() - TRUSTED_MS });
		});
		await changed(env, [me]);
		await vi.waitFor(() => expect(ended.closed()).toBe(CLOSE_ENDED));
		await vi.waitFor(() => expect(alive.said()).toHaveLength(2));
		expect(ended.said()).toHaveLength(1);
		await changed(env, [me]);
		await vi.waitFor(() => expect(alive.said()).toHaveLength(3));
		expect(asked).toHaveBeenCalledTimes(1);
	});

	it("refuses other sites, API keys and plain requests", async () => {
		const status = async (path: string, headers: Record<string, string>) => (await SELF.fetch(`https://live.test${path}`, { headers })).status;
		const upgrade = "websocket";
		expect(await status("/1/s", { upgrade, origin: "https://evil.test" })).toBe(403);
		expect(await status("/1/s", { upgrade, origin: "null" })).toBe(403);
		expect(await status("/1/", { upgrade })).toBe(403);
		expect(await status("/1/s", {})).toBe(426);
		await open(someone(), "s", { origin: "https://live.test" });
	});

	it("tries again when the hub can't be reached, and never throws", async () => {
		const me = someone();
		const web = await open(me);
		let calls = 0;
		const flaky = (fails: number) => ({
			...env,
			LIVE_HUB: { idFromName: (n: string) => env.LIVE_HUB.idFromName(n), get: (id: DurableObjectId) => ({ changed: (t: string[]) => (++calls <= fails ? Promise.reject(new Error("overloaded")) : env.LIVE_HUB.get(id).changed(t)) }) } as unknown as typeof env.LIVE_HUB,
		});
		await changed(flaky(1), [me]);
		await vi.waitFor(() => expect(web.said()).toHaveLength(1));
		const log = vi.spyOn(console, "error").mockImplementation(() => {});
		await changed(flaky(99), [me]);
		expect(log).toHaveBeenCalledOnce();
		log.mockRestore();
	});
});
