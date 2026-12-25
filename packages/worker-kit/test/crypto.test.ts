import { describe, expect, it } from "vitest";
import {
	decryptString,
	encryptString,
	hmacSha256,
	hmacSha256Verify,
	randomHex,
	randomToken,
	sha256Hex,
	signToken,
	timingSafeEqual,
	verifyToken,
} from "../src/crypto";
import { base64, base64url } from "../src/encoding";

const key = base64(crypto.getRandomValues(new Uint8Array(32)));

/** Fixed vectors: mail stores encrypted provider tokens and hands out signed links, so these formats must not change. */
const VECTORS = {
	key: "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
	blob: "YOxO+K883MFE+GJh.eGEDnU/PsIblzOUidOileXojPwx9RBECtkmE2eFrTO/3dTyufbXu",
	token: "eyJvd25lciI6ImFAYi5jIiwibSI6NywiZXhwIjoyMTEyOTQ0NTgyfQ.LXo-5IUbiZhf5Gzjq0TUAlvlojhGiOETWOdmHIWQI2Q",
};

describe("hashing and comparison", () => {
	it("computes SHA-256 hex", async () => {
		expect(await sha256Hex("abc")).toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
		expect(await sha256Hex(new TextEncoder().encode("abc"))).toBe(await sha256Hex("abc"));
	});

	it("compares secrets of any length", async () => {
		expect(await timingSafeEqual("secret", "secret")).toBe(true);
		expect(await timingSafeEqual("secret", "secreT")).toBe(false);
		expect(await timingSafeEqual("secret", "secret-longer")).toBe(false);
		expect(await timingSafeEqual("", "")).toBe(true);
	});

	it("makes random tokens of the expected shape", () => {
		expect(randomToken()).toMatch(/^[A-Za-z0-9_-]{43}$/);
		expect(randomToken(16)).toHaveLength(22);
		expect(randomHex(12)).toMatch(/^[0-9a-f]{24}$/);
		expect(randomToken()).not.toBe(randomToken());
	});

	it("signs and verifies HMAC-SHA256 tags", async () => {
		const tag = await hmacSha256("k", "data");
		expect(await hmacSha256Verify("k", "data", tag)).toBe(true);
		expect(await hmacSha256Verify("k", "datA", tag)).toBe(false);
		expect(await hmacSha256Verify("other", "data", tag)).toBe(false);
	});
});

describe("signed tokens", () => {
	it("round-trips a payload with an expiry", async () => {
		const t = await signToken("s3cret", { owner: "a@b.c" }, 60);
		const p = await verifyToken<{ owner: string }>("s3cret", t);
		expect(p?.owner).toBe("a@b.c");
		expect(p?.exp).toBeGreaterThan(Date.now() / 1000);
	});

	it("rejects a wrong secret, tampering, garbage and expiry", async () => {
		const t = await signToken("s3cret", { owner: "a@b.c" }, 60);
		expect(await verifyToken("other", t)).toBeNull();
		expect(await verifyToken("s3cret", t.slice(0, -2) + "xx")).toBeNull();
		const [, sig] = t.split(".");
		expect(await verifyToken("s3cret", `${base64url(JSON.stringify({ owner: "x", exp: 9e9 }))}.${sig}`)).toBeNull();
		expect(await verifyToken("s3cret", "not-a-token")).toBeNull();
		expect(await verifyToken("s3cret", "a.%%%")).toBeNull();
		expect(await verifyToken("s3cret", `${t}.extra`)).toBeNull();
		expect(await verifyToken("s3cret", undefined)).toBeNull();
		expect(await verifyToken("s3cret", await signToken("s3cret", {}, -1))).toBeNull();
		// explicit clock: valid until exp, rejected after it
		const fixed = await signToken("s3cret", { a: 1 }, 10, 1000);
		expect(await verifyToken("s3cret", fixed, 1009)).not.toBeNull();
		expect(await verifyToken("s3cret", fixed, 1011)).toBeNull();
	});

	it("verifies a known token", async () => {
		expect(await verifyToken("s3cret", VECTORS.token)).toEqual({ owner: "a@b.c", m: 7, exp: 2112944582 });
	});
});

describe("AES-GCM strings", () => {
	it("round-trips and rejects a wrong key or altered blob", async () => {
		const blob = await encryptString(key, "refresh-token ✓");
		expect(blob).toMatch(/^[A-Za-z0-9+/=]+\.[A-Za-z0-9+/=]+$/);
		expect(await decryptString(key, blob)).toBe("refresh-token ✓");
		expect(await encryptString(key, "x")).not.toBe(await encryptString(key, "x"));
		await expect(decryptString(base64(crypto.getRandomValues(new Uint8Array(32))), blob)).rejects.toThrow();
		const [iv, ct] = blob.split(".");
		await expect(decryptString(key, `${iv}.${ct.slice(0, -4)}AAA=`)).rejects.toThrow();
		await expect(decryptString(key, "garbage")).rejects.toThrow();
	});

	it("insists on a 32-byte key", async () => {
		await expect(encryptString(base64(new Uint8Array(16)), "x")).rejects.toThrow(/32 bytes/);
	});

	it("decrypts a known blob", async () => {
		expect(await decryptString(VECTORS.key, VECTORS.blob)).toBe("refresh-token-ünïcode");
	});
});
