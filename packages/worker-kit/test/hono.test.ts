import { Hono } from "hono";
import { HTTPException } from "hono/http-exception";
import { describe, expect, it, vi } from "vitest";
import { clampLimit, cocoSecureHeaders, HttpError, intParam, jsonErrorHandler, jsonNotFound, noStore, readJsonObject } from "../src/hono";

function app(options?: Parameters<typeof jsonErrorHandler>[0]) {
	const a = new Hono();
	a.use("*", cocoSecureHeaders());
	a.use("/api/*", noStore());
	a.get("/api/http-error", () => {
		throw new HttpError(409, "Already exists");
	});
	a.get("/api/hono-exception", () => {
		throw new HTTPException(401, { message: "nope" });
	});
	a.get("/api/boom", () => {
		throw new Error("db password is hunter2");
	});
	a.get("/api/cached", (c) => c.json({ ok: true }, 200, { "cache-control": "public, max-age=60" }));
	a.post("/api/echo", async (c) => c.json(await readJsonObject(c, { maxBytes: 64 })));
	a.notFound(jsonNotFound);
	a.onError(jsonErrorHandler(options));
	return a;
}

describe("jsonErrorHandler", () => {
	it("answers HttpError with its status and message", async () => {
		const res = await app().request("/api/http-error");
		expect(res.status).toBe(409);
		expect(await res.json()).toEqual({ error: "Already exists" });
	});

	it("passes HTTPException responses through", async () => {
		const res = await app().request("/api/hono-exception");
		expect(res.status).toBe(401);
		expect(await res.text()).toBe("nope");
	});

	it("hides unexpected errors (unless told to expose them) and logs them", async () => {
		const log = vi.fn();
		const res = await app({ log }).request("/api/boom");
		expect(res.status).toBe(500);
		expect(await res.json()).toEqual({ error: "Internal server error" });
		expect(log).toHaveBeenCalledOnce();
		const exposed = await app({ exposeInternalErrors: true, log: () => {} }).request("/api/boom");
		expect(await exposed.json()).toEqual({ error: "db password is hunter2" });
	});

	it("answers unknown routes with JSON 404", async () => {
		const res = await app().request("/nope");
		expect(res.status).toBe(404);
		expect(await res.json()).toEqual({ error: "Not found" });
	});
});

describe("headers", () => {
	it("adds security headers and no-store", async () => {
		const res = await app().request("/api/http-error");
		expect(res.headers.get("x-content-type-options")).toBe("nosniff");
		expect(res.headers.get("x-frame-options")).toBe("SAMEORIGIN");
		expect(res.headers.get("cache-control")).toBe("no-store");
	});

	it("keeps a handler's own Cache-Control", async () => {
		const res = await app().request("/api/cached");
		expect(res.headers.get("cache-control")).toBe("public, max-age=60");
	});
});

describe("readJsonObject", () => {
	const post = (body: string, headers: Record<string, string> = {}) =>
		app().request("/api/echo", { method: "POST", body, headers: { "content-type": "application/json", ...headers } });

	it("returns JSON objects", async () => {
		expect(await (await post('{"a":1}')).json()).toEqual({ a: 1 });
	});

	it("rejects non-objects and invalid JSON with 400", async () => {
		for (const body of ["[1]", "1", "null", "{bad", ""]) {
			const res = await post(body);
			expect(res.status, body).toBe(400);
			expect(await res.json()).toEqual({ error: "Expected a JSON object" });
		}
	});

	it("rejects bodies over the limit with 413", async () => {
		expect((await post(JSON.stringify({ a: "x".repeat(100) }))).status).toBe(413);
		expect((await post("{}", { "content-length": "100000" })).status).toBe(413);
	});
});

describe("query numbers", () => {
	it("parses non-negative integers only", () => {
		expect(intParam("12")).toBe(12);
		expect(intParam("0")).toBe(0);
		for (const v of ["", "-1", "1.5", "x", undefined, null]) expect(intParam(v)).toBeUndefined();
	});

	it("clamps page sizes", () => {
		expect(clampLimit(undefined, 30, 50)).toBe(30);
		expect(clampLimit("10", 30, 50)).toBe(10);
		expect(clampLimit("500", 30, 50)).toBe(50);
		expect(clampLimit("abc", 30, 50)).toBe(30);
		expect(clampLimit("-5", 30, 50)).toBe(30);
		expect(clampLimit(7.9, 30, 50)).toBe(7);
	});
});
