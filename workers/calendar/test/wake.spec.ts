import { fakeApiKey } from "@coco/auth-sdk/testing";
import { describe, expect, it } from "vitest";
import { wakePhones } from "../src/push";
import { appEnv, capturePushes, phone, signIn, userPool, v1 } from "./helpers";

const nextUser = userPool(375);

/** A phone that is registered for push. */
async function registered(userId: number, name: string) {
	const { token } = await phone(userId);
	const fcmToken = `fcm-token-${userId}-${name}`;
	await v1(token, "/devices", { body: { installationId: `installation-${userId}-${name}`, name, push: { transport: "fcm", token: fcmToken } } });
	return { token, fcmToken, wake: (at: unknown) => v1(token, "/wake", { method: "PUT", body: { at } }) };
}

describe("waking a phone for its next alarm", () => {
	it("pushes once, to that phone only, when the time has come", async () => {
		await capturePushes(async (pushes) => {
			const user = nextUser();
			const a = await registered(user, "a");
			await registered(user, "b");
			const due = Date.now() + 3_600_000;
			expect(await a.wake(due)).toEqual({ status: 200, data: { ok: true } });
			await wakePhones(appEnv, due - 1);
			expect(pushes).toEqual([]);
			await wakePhones(appEnv, due);
			await wakePhones(appEnv, due + 60_000);
			expect(pushes).toEqual([{ token: a.fcmToken, data: { kind: "sync", app: "calendar" } }]);
			await a.wake(due);
			await a.wake(null);
			await wakePhones(appEnv, due);
			expect(pushes).toHaveLength(1);
		});
	});

	it("refuses what isn't a time, and a phone that isn't registered", async () => {
		const user = nextUser();
		const a = await registered(user, "a");
		for (const at of ["soon", 1.5, -1, undefined]) expect((await a.wake(at)).status).toBe(400);
		for (const token of [signIn(user), fakeApiKey(user)]) expect((await v1(token, "/wake", { method: "PUT", body: { at: Date.now() } })).status).toBe(403);
	});
});
