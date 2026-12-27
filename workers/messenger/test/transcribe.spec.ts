// /api/v1/transcribe: the shared routes of @coco/ai-sdk behind messenger's auth, with the fake Coco AI behind AI.
import { AI_LIMITS } from "@coco/ai-sdk";
import { env, SELF } from "cloudflare:test";
import { expect, it } from "vitest";
import { BASE, signIn } from "./helpers";

const send = async (body: BodyInit | null, { type = "audio/wav", query = "", token = signIn() } = {}) => {
	const r = await SELF.fetch(`${BASE}/api/v1/transcribe${query}`, { method: "POST", headers: { "content-type": type, ...(token ? { authorization: `Bearer ${token}` } : {}) }, body });
	return { status: r.status, data: await r.json<any>() };
};
const isOn = async () => (await SELF.fetch(`${BASE}/api/v1/transcribe`, { headers: { authorization: `Bearer ${signIn()}` } })).json();

it("writes down a recording, only for somebody signed in", async () => {
	expect(await send(new Uint8Array(3), { query: "?language=fa" })).toEqual({ status: 200, data: { text: "3 bytes of audio/wav in fa for 1" } });
	expect((await send(new Uint8Array(3), { token: "" })).status).toBe(401);
	expect(await send("x", { type: "text/plain" })).toEqual({ status: 400, data: { error: "invalid_request", message: "Bad recording" } });
});

it("refuses one that is too long, however it is sent", async () => {
	const part = new Uint8Array(1024 * 1024);
	let sent = 0;
	const endless = new ReadableStream({ pull: (c) => (sent++ > 40 ? c.close() : c.enqueue(part)) });
	expect((await send(endless)).status).toBe(413);
	expect((await send(new Uint8Array(AI_LIMITS.maxAudioBytes + 1))).status).toBe(413);
});

it("says beforehand whether anyone writes down speech", async () => {
	expect(await isOn()).toEqual({ on: true });
	const e = env as { AI?: unknown };
	const ai = e.AI;
	e.AI = undefined;
	try {
		expect(await isOn()).toEqual({ on: false });
		expect((await send(new Uint8Array(3))).status).toBe(501);
	} finally {
		e.AI = ai;
	}
});
