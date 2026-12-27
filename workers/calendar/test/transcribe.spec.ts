import { SELF } from "cloudflare:test";
import { expect, it } from "vitest";
import { BASE, signIn } from "./helpers";

it("writes down what is spoken into the app, through Coco AI", async () => {
	const r = await SELF.fetch(`${BASE}/api/v1/transcribe`, { method: "POST", headers: { "content-type": "audio/wav", authorization: `Bearer ${signIn(100)}` }, body: new Uint8Array(3) });
	expect(await r.json()).toMatchObject({ text: expect.stringContaining("3 bytes of audio/wav") });
});
