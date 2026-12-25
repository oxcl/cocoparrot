// POST /api/v1/translate: the shared route of @coco/ai-sdk behind messenger's auth, with the fake Coco AI behind AI.
import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { BASE, signIn, v1 } from "./helpers";

describe("translate", () => {
	it("401 without credentials", async () => {
		const r = await SELF.fetch(`${BASE}/api/v1/translate`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ target: "en", texts: ["x"] }) });
		expect(r.status).toBe(401);
	});

	it("200 with items in the same order", async () => {
		const r = await v1(signIn(), "/translate", { method: "POST", body: { target: "en", texts: ["a", "ENGLISH: b"], source: "hy" } });
		expect(r.status).toBe(200);
		expect(r.data).toEqual({ target: "en", items: [{ text: "[en] a", from: "xx" }, { text: "ENGLISH: b", from: "en" }] });
	});

	it("400 on bad input, 413 on too many texts", async () => {
		const t = signIn();
		for (const body of [{}, { target: "en" }, { target: "en", texts: [] }, { target: "en", texts: [1] }, { target: 5, texts: ["x"] }, { target: "en", texts: ["x"], source: 3 }, { target: "English", texts: ["x"] }]) {
			const r = await v1(t, "/translate", { method: "POST", body });
			expect(r.status, JSON.stringify(body)).toBe(400);
		}
		expect((await v1(t, "/translate", { method: "POST", body: { target: "en", texts: Array(51).fill("x") } })).status).toBe(413);
	});

	it("whole documents work here too", async () => {
		const r = await v1(signIn(), "/translate/document", { method: "POST", body: { target: "en", html: "<p>a</p>" } });
		expect(r).toEqual({ status: 200, data: { target: "en", from: "xx", html: "<p>[en] a</p>", truncated: false } });
	});

	it("maps provider errors to 502", async () => {
		const t = signIn();
		expect(await v1(t, "/translate", { method: "POST", body: { target: "en", texts: ["UNAVAILABLE"] } })).toEqual({ status: 502, data: { error: "ai_unavailable" } });
	});

	it("501 with a plain message on a server without Coco AI", async () => {
		const e = env as { AI?: unknown };
		const ai = e.AI;
		e.AI = undefined;
		try {
			const r = await v1(signIn(), "/translate", { method: "POST", body: { target: "en", texts: ["a"] } });
			expect(r).toEqual({ status: 501, data: { error: "ai_off", message: "This server isn't set up for translation" } });
		} finally {
			e.AI = ai;
		}
	});
});
