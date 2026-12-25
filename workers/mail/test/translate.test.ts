// POST /api/translate and /api/translate/document: the shared routes of @coco/ai-sdk behind mail's auth, with the fake Coco AI behind AI.
import { SELF } from "cloudflare:test";
import { AI_LIMITS } from "@coco/ai-sdk";
import { FAKE_USERS, fakeAccessToken } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";

const BASE = "https://mail.cocoparrot.com";
const post = (body: unknown, token?: string, path = "") =>
	SELF.fetch(`${BASE}/api/translate${path}`, {
		method: "POST",
		headers: { "content-type": "application/json", ...(token ? { authorization: `Bearer ${token}` } : {}) },
		body: JSON.stringify(body),
	});
const OWNER = fakeAccessToken(FAKE_USERS.owner);

describe("translate", () => {
	it("401 without credentials", async () => {
		expect((await post({ target: "en", texts: ["x"] })).status).toBe(401);
	});

	it("200 with items in the same order", async () => {
		const r = await post({ target: "en", texts: ["a", "ENGLISH: b"] }, OWNER);
		expect(r.status).toBe(200);
		expect(await r.json()).toEqual({ target: "en", items: [{ text: "[en] a", from: "xx" }, { text: "ENGLISH: b", from: "en" }] });
	});

	it("is for people who may read mail, not for scoped API keys", async () => {
		const admin = async (path: string, body: object) => {
			const r = await SELF.fetch(`${BASE}/api/${path}`, { method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${OWNER}` }, body: JSON.stringify(body) });
			expect(r.status).toBe(200);
			return r.json<{ authUserId: number; key: string }>();
		};
		const member = async (name: string, scopes: string[]) => fakeAccessToken((await admin("members", { username: name, scopes })).authUserId);
		const body = { target: "en", texts: ["a"] };
		expect((await post(body, await member("translate-reader", ["read"]))).status).toBe(200);
		expect((await post(body, await member("translate-sender", ["send"]))).status).toBe(403);
		expect((await post(body, (await admin("keys", { name: "Translate bot", scopes: ["read"] })).key)).status).toBe(403);
	});

	it("400 on bad input, 413 on too many texts", async () => {
		for (const body of [{}, { target: "en", texts: [] }, { target: "en", texts: [1] }, { target: 5, texts: ["x"] }, { target: "English", texts: ["x"] }]) {
			expect((await post(body, OWNER)).status, JSON.stringify(body)).toBe(400);
		}
		expect((await post({ target: "en", texts: Array(51).fill("x") }, OWNER)).status).toBe(413);
	});

	it("maps provider errors to 502", async () => {
		const down = await post({ target: "en", texts: ["UNAVAILABLE"] }, OWNER);
		expect([down.status, await down.json()]).toEqual([502, { error: "ai_unavailable" }]);
	});
});

describe("translate a whole mail", () => {
	const document = (body: unknown, token?: string) => post(body, token, "/document");

	it("401 without credentials", async () => {
		expect((await document({ target: "en", text: "x" })).status).toBe(401);
	});

	it("subject with html or text", async () => {
		const html = '<style>p{color:red}</style><!-- c --><p title="a>b">Բարեւ <b>աշխարհ</b></p>';
		const r = await document({ target: "en", subject: "a", html }, OWNER);
		expect(r.status).toBe(200);
		expect(await r.json()).toEqual({ target: "en", from: "xx", subject: "[en] a", html: '<style>p{color:red}</style><!-- c --><p title="a>b">[en] Բարեւ <b>աշխարհ</b></p>', truncated: false });
		expect(await (await document({ target: "en", text: " b", fresh: true }, OWNER)).json()).toEqual({ target: "en", from: "xx", text: " [en] b", truncated: false });
		expect(await (await document({ target: "en", subject: "a", html: "<p>ENGLISH: b</p>" }, OWNER)).json()).toEqual({ target: "en", from: "en", subject: "a", html: "<p>ENGLISH: b</p>", truncated: false });
	});

	it("400 on bad input, 413 on a body over the limit", async () => {
		for (const body of [{}, { target: "en" }, { target: "en", html: "a", text: "b" }, { target: "en", html: 1 }, { target: "en", text: "a", fresh: "yes" }, { text: "a" }, { target: "English", text: "a" }]) {
			expect((await document(body, OWNER)).status, JSON.stringify(body)).toBe(400);
		}
		expect((await document({ target: "en", html: "x".repeat(AI_LIMITS.maxDocumentBytes) }, OWNER)).status).toBe(413);
		// Far more than one translate request may have: mails carry their inline pictures.
		expect((await document({ target: "en", html: `<img src="data:image/png;base64,${"A".repeat(3_000_000)}">a` }, OWNER)).status).toBe(200);
	});

	it("maps provider errors to 502", async () => {
		const down = await document({ target: "en", subject: "UNAVAILABLE", text: "x" }, OWNER);
		expect([down.status, await down.json()]).toEqual([502, { error: "ai_unavailable" }]);
	});
});
