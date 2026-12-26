import { env } from "cloudflare:test";
import { base64url, fromBase64url, utf8Decode } from "@coco/worker-kit";
import { afterEach, describe, expect, it, vi } from "vitest";
import { deliver, encrypt, MAX_BODY, packData, parsePushRegistration, parseWebPushAddress } from "../src/index";

afterEach(() => void vi.restoreAllMocks());

/** The example of RFC 8291, appendix A. */
const RFC = {
	p256dh: "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
	auth: "BTBZMqHH6r4Tts7J_aSIgg",
	theirPrivate: "q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94",
	ourPrivate: "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw",
	ourPublic: "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8",
	salt: "DGv6ra1nlYgDCS1FRnbzlw",
	body: "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
};

const address = (endpoint: string) => JSON.stringify({ endpoint, p256dh: RFC.p256dh, auth: RFC.auth });
const inflate = async (b: Uint8Array<ArrayBuffer>) => JSON.parse(utf8Decode(await new Response(new Blob([b]).stream().pipeThrough(new DecompressionStream("deflate-raw"))).arrayBuffer()));

describe("web push", () => {
	it("encrypts as the standard's example says", async () => {
		const pub = fromBase64url(RFC.ourPublic);
		const jwk = { kty: "EC", crv: "P-256", x: base64url(pub.slice(1, 33)), y: base64url(pub.slice(33)), d: RFC.ourPrivate };
		const curve = { name: "ECDH", namedCurve: "P-256" };
		const { d: _, ...open } = jwk;
		const keys = {
			privateKey: await crypto.subtle.importKey("jwk", jwk, curve, true, ["deriveBits"]),
			publicKey: await crypto.subtle.importKey("jwk", open, curve, true, []),
		} as CryptoKeyPair;
		expect(base64url(await encrypt("When I grow up, I want to be a watermelon", RFC, { keys, salt: fromBase64url(RFC.salt) }))).toBe(RFC.body);
	});

	it("takes only an address on the internet, with keys of the right length", () => {
		expect(parseWebPushAddress(address("https://ntfy.sh/abc?up=1"))).toMatchObject({ endpoint: "https://ntfy.sh/abc?up=1" });
		expect(parsePushRegistration({ transport: "unified", token: address("https://ntfy.sh/abc") }).transport).toBe("unified");
		for (const bad of ["http://ntfy.sh/a", "https://localhost/a", "https://10.0.0.1/a", "https://[::1]/a", "https://2130706433/a", "https://a:b@ntfy.sh/a", "ftp://ntfy.sh/a", "nonsense"]) {
			expect(parseWebPushAddress(address(bad)), bad).toBeNull();
		}
		expect(parseWebPushAddress(JSON.stringify({ endpoint: "https://ntfy.sh/a", p256dh: RFC.p256dh, auth: "short" }))).toBeNull();
		expect(parseWebPushAddress(JSON.stringify({ endpoint: "https://ntfy.sh/a", p256dh: RFC.auth, auth: RFC.auth }))).toBeNull();
		expect(parseWebPushAddress("null")).toBeNull();
	});

	it("cuts a long text until the message fits, and keeps the rest", async () => {
		const noise = (n: number) => Array.from(crypto.getRandomValues(new Uint16Array(n)), (v) => String.fromCodePoint(0x4e00 + (v % 20000))).join("");
		const packed = await packData({ kind: "item", app: "mail", id: "1", snippet: noise(1000), data: '{"a":1}' });
		expect((await encrypt(packed, RFC)).length).toBeLessThanOrEqual(MAX_BODY);
		const back = await inflate(packed);
		expect(back).toMatchObject({ kind: "item", app: "mail", id: "1", data: '{"a":1}' });
		expect(back.snippet.length).toBeGreaterThan(300);
		await expect(packData({ kind: "item", title: noise(3000) })).rejects.toThrow("too long");
		// Persian text of the full length fits uncut.
		expect((await inflate(await packData({ snippet: "سلام، فردا ساعت ده همدیگر را می‌بینیم. ".repeat(25) }))).snippet).not.toContain("…");
	});

	it("posts it, and forgets an address that is gone", async () => {
		vi.spyOn(console, "error").mockImplementation(() => {});
		const calls: { url: string; headers: Record<string, string> }[] = [];
		vi.spyOn(globalThis, "fetch").mockImplementation(async (url, init) => {
			calls.push({ url: String(url), headers: init!.headers as Record<string, string> });
			return new Response(null, { status: String(url).endsWith("gone") ? 410 : String(url).endsWith("busy") ? 503 : 201 });
		});
		const to = ["fine", "gone", "busy"].map((id) => ({ id, sessionId: id, transport: "unified" as const, token: address(`https://push.example.org/${id}`) }));
		const gone = await deliver({ PUSH_HUB: env.PUSH_HUB }, to, { kind: "sync", app: "pills" });
		expect(gone.map((d) => d.id)).toEqual(["gone"]);
		expect(calls).toHaveLength(3);
		expect(calls[0].headers).toMatchObject({ "content-encoding": "aes128gcm", ttl: "259200", topic: "sync" });
		await deliver({ PUSH_HUB: env.PUSH_HUB }, to.slice(0, 1), { kind: "item", app: "pills", expiresAt: String(Date.now() + 60_500) });
		expect(calls[3].headers.ttl).toBe("60");
		expect(calls[3].headers.topic).toBeUndefined();
	});
});
