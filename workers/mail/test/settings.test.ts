// What a person set in the app is the same on all their phones (@coco/worker-kit's saveSettings, tested in full with Messenger).
import { SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey } from "@coco/auth-sdk/testing";
import { expect, it } from "vitest";

async function save(token: string, settings: unknown) {
	const res = await SELF.fetch("https://mail.cocoparrot.com/api/device/settings", { method: "PUT", headers: { "content-type": "application/json", authorization: `Bearer ${token}` }, body: JSON.stringify({ settings }) });
	return { status: res.status, data: await res.json<any>() };
}
const owner = fakeAccessToken(FAKE_USERS.owner);

it("keeps the latest change of each setting, for its own person only", async () => {
	expect((await save(owner, [{ name: "calendar", value: "shamsi", at: 20 }])).data.settings).toEqual([{ name: "calendar", value: "shamsi", at: 20 }]);
	expect((await save(owner, [{ name: "calendar", value: "gregorian", at: 10 }])).data.settings).toMatchObject([{ value: "shamsi" }]);
	expect((await save(owner, [{ name: "calendar", value: null, at: 30 }])).data.settings).toEqual([{ name: "calendar", value: null, at: 30 }]);
	expect(await save(fakeAccessToken(FAKE_USERS.alice), [])).toEqual({ status: 200, data: { settings: [] } });
});

it("takes only settings, from a signed-in phone", async () => {
	expect((await save(owner, "all")).status).toBe(400);
	expect((await save(fakeApiKey(FAKE_USERS.owner), [])).status).toBe(403);
});
