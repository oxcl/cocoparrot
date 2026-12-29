import { describe, expect, it } from "vitest";
import { capturePushes, createUser, device, json, login, pair, pushToken, setPush, settle, unique } from "./helpers";

type Setting = { name: string; value: string | null; at: number };
const save = async (phone: string, settings: Setting[] = []) => {
	const res = await device(phone, "/settings", { method: "PUT", body: JSON.stringify({ settings }) });
	expect(res.status).toBe(200);
	return (await res.json<{ settings: Setting[] }>()).settings;
};
const of = (all: Setting[], name: string) => all.find((s) => s.name === name);
const jpeg = (size = 2000) => new Uint8Array(size).fill(7).with(0, 0xff).with(1, 0xd8).with(2, 0xff);
const picture = (phone: string, id: string, body?: Uint8Array) => device(phone, `/backgrounds/${id}`, body ? { method: "PUT", body } : {});

describe("settings", () => {
	it("are the same on all phones of a person, and the latest change counts", async () => {
		const [a, b] = [await pair("A"), await pair("B")];
		const name = unique();
		await save(a, [{ name, value: "dusk", at: 1000 }]);
		expect(of(await save(b), name)).toEqual({ name, value: "dusk", at: 1000 });
		// Changed earlier on the other phone, but it says so later.
		expect(of(await save(b, [{ name, value: "dots", at: 900 }]), name)!.value).toBe("dusk");
		await save(b, [{ name, value: null, at: 2000 }]);
		expect(of(await save(a), name)).toEqual({ name, value: null, at: 2000 });
	});

	it("of a phone whose clock is ahead don't win for ever", async () => {
		const a = await pair("A");
		const name = unique();
		const saved = of(await save(a, [{ name, value: "1", at: Date.now() + 1e10 }]), name)!;
		expect(saved.at).toBeLessThanOrEqual(Date.now());
	});

	it("are only the person's own, with their pictures", async () => {
		const owner = await pair("A");
		const member = await createUser(await login(), "member", []);
		const other = await pair("M", member.username);
		const name = unique();
		const id = crypto.randomUUID();
		await save(owner, [{ name, value: "x", at: 1 }]);
		expect((await picture(owner, id, jpeg())).status).toBe(200);
		expect(of(await save(other), name)).toBeUndefined();
		expect((await picture(other, id)).status).toBe(404);
		expect(new Uint8Array(await (await picture(owner, id)).arrayBuffer())).toEqual(jpeg());
	});

	it("tell the other phones, and only when something changed", async () => {
		const [a, b] = [await pair("A"), await pair("B")];
		await setPush(b, { transport: "unified", token: pushToken("settings-b") });
		const name = unique();
		await capturePushes(async (pushes) => {
			await save(a, [{ name, value: "x", at: 5 }]);
			await settle();
			expect(pushes.map((p) => p.data.kind)).toEqual(["sync"]);
			await save(a, [{ name, value: "x", at: 5 }]);
			await settle();
			expect(pushes).toHaveLength(1);
		});
	});

	it("refuse what isn't one", async () => {
		const a = await pair("A");
		for (const settings of [undefined, [{ name: "", value: "x", at: 1 }], [{ name: "x", value: 3, at: 1 }], [{ name: "x", value: "x".repeat(1001), at: 1 }], [{ name: "x", value: "x" }]]) {
			expect((await device(a, "/settings", { method: "PUT", headers: json, body: JSON.stringify({ settings }) })).status).toBe(400);
		}
		expect((await picture(a, "nope", jpeg())).status).toBe(404);
		expect((await picture(a, crypto.randomUUID(), new Uint8Array(100))).status).toBe(415);
		expect((await picture(a, crypto.randomUUID(), jpeg(1_400_001))).status).toBe(413);
		expect((await picture(a, crypto.randomUUID(), jpeg(1_400_000))).status).toBe(200);
	});
});
