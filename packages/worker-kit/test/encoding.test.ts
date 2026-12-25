import { describe, expect, it } from "vitest";
import { base64, base64url, fromBase64, fromBase64url, hex, pemToDer, toBytes, utf8Decode } from "../src/encoding";

describe("encoding", () => {
	it("round-trips base64 and base64url for every length and byte value", () => {
		for (let n = 0; n < 70; n++) {
			const bytes = new Uint8Array(n).map((_, i) => (i * 37 + n) & 0xff);
			expect(fromBase64(base64(bytes))).toEqual(bytes);
			const url = base64url(bytes);
			expect(url).not.toMatch(/[+/=]/);
			expect(fromBase64url(url)).toEqual(bytes);
		}
	});

	it("matches the known RFC 4648 vectors", () => {
		expect(base64("foobar")).toBe("Zm9vYmFy");
		expect(base64("fo")).toBe("Zm8=");
		expect(base64url(new Uint8Array([0xfb, 0xff]))).toBe("-_8");
		expect(base64(new Uint8Array([0xfb, 0xff]))).toBe("+/8=");
		expect(utf8Decode(fromBase64url("Zm8"))).toBe("fo");
	});

	it("encodes strings as UTF-8 and handles large inputs without overflowing the stack", () => {
		expect(utf8Decode(fromBase64(base64("héllo ✓")))).toBe("héllo ✓");
		const big = new Uint8Array(3_000_000).fill(7);
		expect(fromBase64(base64(big)).length).toBe(big.length);
	});

	it("accepts ArrayBuffer and typed-array views (respecting offsets)", () => {
		const buf = new Uint8Array([1, 2, 3, 4]).buffer;
		expect(hex(buf)).toBe("01020304");
		expect(hex(new Uint8Array(buf, 1, 2))).toBe("0203");
		expect(toBytes(new DataView(buf, 2))).toEqual(new Uint8Array([3, 4]));
	});

	it("decodes PEM bodies", () => {
		const pem = `-----BEGIN PRIVATE KEY-----\n${base64(new Uint8Array([9, 8, 7]))}\n-----END PRIVATE KEY-----\n`;
		expect(pemToDer(pem)).toEqual(new Uint8Array([9, 8, 7]));
	});
});
