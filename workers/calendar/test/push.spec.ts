// How a phone is reached. The transports themselves are tested in packages/push.
import { SELF } from "cloudflare:test";
import { fakeApiKey } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";
import { wakePhones } from "../src/push";
import { appEnv, BASE, capturePushes, event, phone, sync, userPool, v1 } from "./helpers";

const nextUser = userPool(400);
const SYNC = { kind: "sync", app: "calendar" };
const SOCKET = { transport: "socket" };

async function registered(userId: number, name: string, push: unknown) {
	const p = await phone(userId);
	const body = { installationId: `installation-${userId}-${name}`, name, push };
	const r = await v1(p.token, "/devices", { body });
	return { ...p, body, status: r.status, data: r.data, deviceId: r.data.deviceId as string };
}
const pushOf = async (token: string, id: string) => (await v1(token, "/devices")).data.devices.find((d: any) => d.id === id)?.push;
const put = (token: string, body: unknown) => v1(token, "/push", { method: "PUT", body });
const settle = () => new Promise((r) => setTimeout(r, 50));

const socketRequest = (headers: Record<string, string>) => SELF.fetch(`${BASE}/api/v1/push/socket`, { headers: { upgrade: "websocket", ...headers } });
async function connect(token: string) {
	const ws = (await socketRequest({ authorization: `Bearer ${token}` })).webSocket!;
	const got: Record<string, string>[] = [];
	const closed: number[] = [];
	ws.addEventListener("message", (e) => void got.push(JSON.parse(e.data as string).data));
	ws.addEventListener("close", (e) => void closed.push(e.code));
	ws.accept();
	return { got, closed };
}

describe("how a phone is reached", () => {
	it("is what the phone says, and stays when it says nothing", async () => {
		const p = await registered(nextUser(), "a", SOCKET);
		expect(p.data.pushTransports).toEqual(["socket", "unified"]);
		await v1(p.token, "/devices", { body: { ...p.body, push: undefined } });
		expect(await pushOf(p.token, p.deviceId)).toBe("socket");
		// Google's push needs the Firebase key, which this server hasn't.
		const refused = await put(p.token, { transport: "fcm", token: "fcm-token-1234" });
		expect([refused.status, refused.data.error]).toEqual([409, "push_unsupported"]);
		expect(await pushOf(p.token, p.deviceId)).toBe("socket");
		for (const bad of [{ transport: "pigeon" }, { transport: "unified", token: "nowhere" }, null]) expect((await put(p.token, bad)).status).toBe(400);
		expect((await put(p.token, { transport: "none" })).status).toBe(200);
		expect(await pushOf(p.token, p.deviceId)).toBe("none");
	});

	it("is for a phone's own access token: no cookie, no API key", async () => {
		const user = nextUser();
		const p = await registered(user, "a", SOCKET);
		expect((await put(fakeApiKey(user), SOCKET)).status).toBe(403);
		expect((await socketRequest({ cookie: `coco_at=${p.token}` })).status).toBe(403);
		expect((await socketRequest({})).status).toBe(401);
	});

	it("over its own connection: a change made elsewhere, and its next alarm, to that phone alone", async () => {
		const user = nextUser();
		const [a, b] = [await registered(user, "a", SOCKET), await registered(user, "b", SOCKET)];
		const [onA, onB] = [await connect(a.token), await connect(b.token)];
		await sync(a.token, { events: [event(a.calendarId)] });
		await settle();
		expect([onA.got, onB.got]).toEqual([[], [SYNC]]);
		const due = Date.now() + 3_600_000;
		await v1(a.token, "/wake", { method: "PUT", body: { at: due } });
		await wakePhones(appEnv, due);
		await settle();
		expect([onA.got, onB.got]).toEqual([[SYNC], [SYNC]]);
		await v1(a.token, `/devices/${a.deviceId}`, { method: "DELETE" });
		await settle();
		expect([onA.closed, onB.closed]).toEqual([[4001], []]);
	});

	it("moves with Google's token to the phone that registered it last", async () => {
		await capturePushes(async () => {
			const push = { transport: "fcm", token: "one-token-for-two" };
			const [a, b] = [await registered(nextUser(), "a", push), await registered(nextUser(), "b", push)];
			expect([await pushOf(a.token, a.deviceId), await pushOf(b.token, b.deviceId)]).toEqual(["none", "fcm"]);
		});
	});
});
