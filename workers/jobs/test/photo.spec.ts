import { env, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { agent, application, BASE, call, lastActivity, ok, signIn, undo } from "./helpers";
import { NARROW, PHOTO } from "./jpeg";
import { readPdf } from "./pdf";

const photo = (method: string, body?: Uint8Array<ArrayBuffer>, token = signIn()) => SELF.fetch(`${BASE}/api/profile/photo`, { method, headers: { authorization: `Bearer ${token}` }, body });
const basics = async () => (await ok(signIn(), "GET", "/profile")).basics;
const cvOf = async (id: string) => readPdf(new Uint8Array(await (await SELF.fetch(`${BASE}/api/jobs/${id}/cv.pdf`, { headers: { authorization: `Bearer ${signIn()}` } })).arrayBuffer()));

beforeEach(async () => {
	await photo("DELETE");
});

describe("the owner's photo", () => {
	it("is kept, replaced by nothing worse, taken away, and comes back with undo", async () => {
		expect((await photo("GET")).status).toBe(404);
		expect((await photo("PUT", PHOTO)).status).toBe(200);
		expect(new Uint8Array(await (await photo("GET")).arrayBuffer())).toEqual(PHOTO);
		const { photo: hash } = await basics();
		expect(hash).toMatch(/^[0-9a-f]{64}$/);
		for (const [file, says] of [[NARROW, "too small"], [new TextEncoder().encode("<svg onload=alert(1)>"), "JPEG"], [PHOTO.slice(0, 20), "JPEG"], [new Uint8Array(2 * 1024 * 1024 + 1), "too large"]] as const) {
			const r = await photo("PUT", file as Uint8Array<ArrayBuffer>);
			expect(r.status).toBeGreaterThanOrEqual(400);
			expect(await r.text()).toContain(says);
		}
		expect((await basics()).photo).toBe(hash);
		expect((await photo("DELETE")).status).toBe(200);
		expect((await photo("GET")).status).toBe(404);
		expect((await undo((await lastActivity()).id)).status).toBe(200);
		expect((await photo("GET")).status).toBe(200);
	});

	it("is only for the owner", async () => {
		await photo("PUT", PHOTO);
		const { key } = await agent();
		for (const method of ["GET", "DELETE"]) expect((await photo(method, undefined, key)).status).toBe(403);
		expect((await photo("PUT", PHOTO, key)).status).toBe(403);
		expect((await SELF.fetch(`${BASE}/api/profile/photo`)).status).toBe(401);
		expect((await call(key, "PUT", "/profile/basics", { photo: "x" })).status).toBe(400);
	});

	it("is on the CV that asks for it as soon as there is one, and on no other", async () => {
		await ok(signIn(), "PUT", "/profile/basics", { name: "Mika Beispiel" });
		const [a, plain] = [await application(), await application()];
		expect((await a.complete({ cv: { ...a.cv(), photo: "yes" } })).data.error).toBe("cv.photo must be true or false");
		await env.DB.prepare("UPDATE jobs_work SET status = 'waiting', claim = NULL WHERE status = 'claimed'").run();
		await a.complete({ cv: { ...a.cv(), photo: true } });
		await plain.complete({ cv: plain.cv() });
		const without = await a.get();
		expect(without).toMatchObject({ status: "ready", cv: { photo: "missing" }, nextStep: expect.stringContaining("add one in Profile, Basics") });
		expect((await a.item("submit")).why).toContain("your photo");
		expect((await cvOf(a.job.id)).raw).not.toContain("/Subtype /Image");

		await photo("PUT", PHOTO);
		const made = await a.get();
		expect(made).toMatchObject({ status: "ready", cv: { photo: "yes" }, nextStep: "Submit it, then mark it submitted." });
		expect(made.cv.pdf.hash).not.toBe(without.cv.pdf.hash);
		const file = await cvOf(a.job.id);
		expect(file.raw).toContain("/Subtype /Image");
		expect(file.pages).toBe(1);
		expect((await cvOf(plain.job.id)).raw).not.toContain("/Subtype /Image");
		expect((await plain.get()).cv.photo).toBe("no");
	});
});
