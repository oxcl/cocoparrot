import { env, evictDurableObject, runDurableObjectAlarm, runInDurableObject, SELF } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import { CLOSE_ENDED, CLOSE_REPLACED, hubFor, MAX_QUEUED, MAX_QUEUED_MS } from "../src/index";

let seq = 0;
const newDevice = () => `device-${++seq}`;
const item = (n: number) => ({ kind: "item", id: String(n) });
const sync = { kind: "sync", app: "sms" };

/** A phone's end of the socket: what it got, how it was closed. */
async function connect(device: string, session = "s1") {
	const res = await SELF.fetch(`https://push.test/${device}/${session}`, { headers: { upgrade: "websocket" } });
	expect(res.status).toBe(101);
	const ws = res.webSocket!;
	const got: { id: string; data: Record<string, string> }[] = [];
	const raw: string[] = [];
	let closed: number | null = null;
	ws.addEventListener("message", (e) => {
		raw.push(String(e.data));
		if (String(e.data).startsWith("{")) got.push(JSON.parse(String(e.data)));
	});
	ws.addEventListener("close", (e) => {
		closed = e.code;
	});
	ws.accept();
	return { ws, got, raw, closed: () => closed, ack: (id: string) => ws.send(JSON.stringify({ ack: id })) };
}

const queued = (device: string) =>
	runInDurableObject(hubFor(env, device), (_hub, state) => {
		const tables = state.storage.sql.exec("SELECT name FROM sqlite_master WHERE name = 'queue'").toArray();
		return tables.length ? state.storage.sql.exec<{ data: string }>("SELECT data FROM queue ORDER BY seq").toArray().map((r) => JSON.parse(r.data)) : [];
	});

describe("PushHub", () => {
	it("sends to the connected phone and forgets a message once it is acked", async () => {
		const d = newDevice();
		const phone = await connect(d);
		await hubFor(env, d).deliver("s1", item(1));
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([item(1)]));
		expect(await queued(d)).toEqual([item(1)]);
		phone.ack(phone.got[0].id);
		await vi.waitFor(async () => expect(await queued(d)).toEqual([]));
	});

	it("keeps messages for a phone that is away, in order, and sends unacked ones again with the same ids", async () => {
		const d = newDevice();
		for (const n of [1, 2, 3]) await hubFor(env, d).deliver("s1", item(n));
		const first = await connect(d);
		await vi.waitFor(() => expect(first.got.map((m) => m.data.id)).toEqual(["1", "2", "3"]));
		first.ack(first.got[1].id);
		await vi.waitFor(async () => expect(await queued(d)).toHaveLength(2));
		const second = await connect(d);
		await vi.waitFor(() => expect(second.got).toEqual([first.got[0], first.got[2]]));
	});

	it("keeps only the newest unacked sync", async () => {
		const d = newDevice();
		for (const m of [sync, item(1), sync, item(2), sync]) await hubFor(env, d).deliver("s1", m);
		expect(await queued(d)).toEqual([item(1), item(2), sync]);
	});

	it("keeps at most MAX_QUEUED messages, the newest", async () => {
		const d = newDevice();
		for (let n = 1; n <= MAX_QUEUED + 3; n++) await hubFor(env, d).deliver("s1", item(n));
		const q = await queued(d);
		expect(q).toHaveLength(MAX_QUEUED);
		expect([q[0].id, q.at(-1).id]).toEqual(["4", String(MAX_QUEUED + 3)]);
	});

	it("drops messages older than MAX_QUEUED_MS by alarm, whether or not the phone comes back", async () => {
		const d = newDevice();
		await hubFor(env, d).deliver("s1", item(1));
		await hubFor(env, d).deliver("s1", item(2));
		const age = (id: string, ms: number) =>
			runInDurableObject(hubFor(env, d), (_h, state) => {
				state.storage.sql.exec("UPDATE queue SET created_at = created_at - ? WHERE json_extract(data, '$.id') = ?", ms, id);
			});
		await age("1", MAX_QUEUED_MS);
		expect(await runDurableObjectAlarm(hubFor(env, d))).toBe(true);
		expect(await queued(d)).toEqual([item(2)]);
		// Set again for what is left.
		await age("2", MAX_QUEUED_MS);
		expect(await runDurableObjectAlarm(hubFor(env, d))).toBe(true);
		expect(await queued(d)).toEqual([]);
		expect(await runDurableObjectAlarm(hubFor(env, d))).toBe(false);
	});

	it("doesn't send an expired message on connect", async () => {
		const d = newDevice();
		await hubFor(env, d).deliver("s1", item(1));
		await runInDurableObject(hubFor(env, d), (_h, state) => void state.storage.sql.exec("UPDATE queue SET created_at = 0"));
		await hubFor(env, d).deliver("s1", item(2));
		const phone = await connect(d);
		await vi.waitFor(() => expect(phone.got.map((m) => m.data.id)).toEqual(["2"]));
	});

	it("doesn't send a message after the moment it names, however young it is", async () => {
		const d = newDevice();
		const [past, later] = [Date.now() - 1, Date.now() + 60_000].map((t) => String(t));
		for (const [n, expiresAt] of [[1, past], [2, later]] as const) await hubFor(env, d).deliver("s1", { ...item(n), expiresAt });
		const phone = await connect(d);
		await vi.waitFor(() => expect(phone.got.map((m) => m.data.id)).toEqual(["2"]));
	});

	it("a newer socket replaces the older one", async () => {
		const d = newDevice();
		const old = await connect(d);
		const now = await connect(d);
		await vi.waitFor(() => expect(old.closed()).toBe(CLOSE_REPLACED));
		await hubFor(env, d).deliver("s1", item(1));
		await vi.waitFor(() => expect(now.got).toHaveLength(1));
		expect(old.got).toEqual([]);
		expect(now.closed()).toBeNull();
	});

	it("end closes the session's socket with 4001 and leaves nothing stored; the phone can start over", async () => {
		const d = newDevice();
		const phone = await connect(d);
		await hubFor(env, d).deliver("s1", item(1));
		await hubFor(env, d).end("s1");
		await vi.waitFor(() => expect(phone.closed()).toBe(CLOSE_ENDED));
		await runInDurableObject(hubFor(env, d), async (_h, state) => {
			expect(state.storage.sql.exec("SELECT name FROM sqlite_master WHERE name = 'queue'").toArray()).toEqual([]);
			expect(await state.storage.getAlarm()).toBeNull();
		});
		await hubFor(env, d).deliver("s2", item(2));
		const again = await connect(d, "s2");
		await vi.waitFor(() => expect(again.got.map((m) => m.data)).toEqual([item(2)]));
	});

	it("a socket gets only its own session's messages, and ending an older session leaves the new one alone", async () => {
		const d = newDevice();
		const phone = await connect(d, "s2");
		await hubFor(env, d).end("s1");
		await hubFor(env, d).deliver("s3", item(1));
		await hubFor(env, d).deliver("s2", item(2));
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([item(2)]));
		expect(phone.closed()).toBeNull();
	});

	it("messages belong to a session: ending the old one keeps what waits for the new one", async () => {
		const d = newDevice();
		const hub = hubFor(env, d);
		for (const [session, m] of [["s1", sync], ["s1", item(1)], ["s2", sync], ["s2", item(2)]] as const) await hub.deliver(session, m);
		expect(await queued(d)).toEqual([sync, item(1), sync, item(2)]);
		await hub.end("s1");
		expect(await queued(d)).toEqual([sync, item(2)]);
		expect(await runInDurableObject(hub, (_h, state) => state.storage.getAlarm())).not.toBeNull();
		const phone = await connect(d, "s2");
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([sync, item(2)]));
		await hub.end("s2");
		expect(await queued(d)).toEqual([]);
	});

	it("doesn't send a phone what waited for another session", async () => {
		const d = newDevice();
		await hubFor(env, d).deliver("s1", item(1));
		await hubFor(env, d).deliver("s2", item(2));
		const phone = await connect(d, "s2");
		await vi.waitFor(() => expect(phone.got.map((m) => m.data)).toEqual([item(2)]));
	});

	it("keepContainers forgets the items of every other container, and nothing else", async () => {
		const d = newDevice();
		const [one, two] = [{ ...item(1), container: "1" }, { ...item(2), container: "2" }];
		for (const m of [one, two, sync]) await hubFor(env, d).deliver("s1", m);
		await hubFor(env, d).keepContainers(["2", "3"]);
		expect(await queued(d)).toEqual([two, sync]);
		await hubFor(env, d).keepContainers([]);
		expect(await queued(d)).toEqual([sync]);
	});

	it("survives hibernation: same socket, ping answered, later messages and acks work", async () => {
		const d = newDevice();
		const phone = await connect(d);
		await hubFor(env, d).deliver("s1", item(1));
		await evictDurableObject(hubFor(env, d));
		phone.ws.send("ping");
		await vi.waitFor(() => expect(phone.raw).toContain("pong"));
		await hubFor(env, d).deliver("s1", item(2));
		await vi.waitFor(() => expect(phone.got.map((m) => m.data.id)).toEqual(["1", "2"]));
		for (const m of phone.got) phone.ack(m.id);
		await vi.waitFor(async () => expect(await queued(d)).toEqual([]));
	});

	it("ignores anything from the phone that isn't an ack of its own", async () => {
		const d = newDevice();
		const phone = await connect(d);
		await hubFor(env, d).deliver("s1", item(1));
		for (const junk of ["", "hello", "null", "[]", "{}", '{"ack":1}', '{"ack":"other"}', "x".repeat(5000)]) phone.ws.send(junk);
		phone.ws.send(new Uint8Array([1, 2, 3]));
		phone.ws.send("ping");
		await vi.waitFor(() => expect(phone.raw).toContain("pong"));
		expect(await queued(d)).toEqual([item(1)]);
		expect(phone.closed()).toBeNull();
	});

	it("a phone hanging up is cleaned up, and its messages wait", async () => {
		const d = newDevice();
		const phone = await connect(d);
		phone.ws.close(1000);
		await vi.waitFor(() => runInDurableObject(hubFor(env, d), (_h, state) => expect(state.getWebSockets()).toHaveLength(0)));
		await hubFor(env, d).deliver("s1", item(1));
		expect(await queued(d)).toEqual([item(1)]);
	});

	it("is only a WebSocket", async () => {
		expect((await hubFor(env, newDevice()).fetch("https://push-hub/")).status).toBe(426);
	});
});
