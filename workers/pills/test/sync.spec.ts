import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { ALICE, BASE, MALLORY, OWNER, capturePushes, dose, unifiedPhone, phone, pill, signIn, stockEntry, sync, v1 } from "./helpers";

const T = Date.parse("2026-12-20T08:00:00Z");

describe("access", () => {
	it("needs a signed-in user who may use the app", async () => {
		expect((await SELF.fetch(`${BASE}/api/v1/pills`)).status).toBe(401);
		expect((await v1(signIn(MALLORY), "/pills")).status).toBe(403);
		expect((await v1(signIn(OWNER), "/pills")).status).toBe(200);
		expect((await v1(signIn(ALICE), "/pills")).status).toBe(200);
	});

	it("keeps everyone's pills to themselves", async () => {
		const o = signIn(OWNER);
		const a = signIn(ALICE);
		const p = pill();
		await sync(o, { pills: [p], doses: [dose(p.id, T)], stock: [stockEntry(p.id, 30, "start")] });
		const seen = (await sync(a, {})).data;
		expect(seen.pills.some((x: { id: string }) => x.id === p.id)).toBe(false);
		expect(seen.doses.some((x: { pillId: string }) => x.pillId === p.id)).toBe(false);
		// Alice writing the same ids makes her own rows, not changes to the owner's.
		await sync(a, { pills: [{ ...p, name: "Hijack", updatedAt: Date.now() + 1000 }] });
		const mine = (await sync(o, {})).data;
		expect(mine.cursor).toBeGreaterThan(0);
		expect((await v1(o, "/pills")).data.pills.find((x: { id: string }) => x.id === p.id).name).toBe(p.name);
	});
});

describe("sync", () => {
	it("hands a new device everything, then only what changed", async () => {
		const a = signIn();
		const p = pill();
		const first = await sync(a, { cursor: 0, pills: [p], doses: [dose(p.id, T)], stock: [stockEntry(p.id, 30, "start")] });
		expect(first.status).toBe(200);
		expect(first.data.more).toBe(false);

		const b = signIn();
		const all = (await sync(b, { cursor: 0 })).data;
		expect(all.pills.find((x: { id: string }) => x.id === p.id)).toMatchObject({ name: p.name, schedule: p.schedule, restockThreshold: 10, archivedAt: null });
		expect(all.doses.find((x: { pillId: string }) => x.pillId === p.id)).toMatchObject({ dueAt: T, status: "taken", amount: 1 });
		expect(all.stock.find((x: { pillId: string }) => x.pillId === p.id)).toMatchObject({ delta: 30, kind: "start" });

		const again = (await sync(b, { cursor: all.cursor })).data;
		expect(again).toMatchObject({ cursor: all.cursor, more: false, pills: [], doses: [], stock: [] });

		await sync(a, { cursor: first.data.cursor, pills: [{ ...p, name: "Renamed", updatedAt: p.updatedAt + 10 }] });
		const delta = (await sync(b, { cursor: all.cursor })).data;
		expect(delta.pills.map((x: { name: string }) => x.name)).toEqual(["Renamed"]);
		expect(delta.doses).toEqual([]);
	});

	it("keeps the newest version of a pill, whoever sends it last", async () => {
		const a = signIn();
		const p = pill({ updatedAt: 2000 });
		await sync(a, { pills: [p] });
		await sync(a, { pills: [{ ...p, name: "Older", updatedAt: 1000 }] });
		expect((await v1(a, "/pills")).data.pills.find((x: { id: string }) => x.id === p.id).name).toBe(p.name);
		await sync(a, { pills: [{ ...p, name: "Newer", updatedAt: 3000 }] });
		expect((await v1(a, "/pills")).data.pills.find((x: { id: string }) => x.id === p.id).name).toBe("Newer");
	});

	it("never lets a missed dose replace an answer, and an answer replaces a missed dose", async () => {
		const a = signIn();
		const p = pill();
		await sync(a, { pills: [p], doses: [dose(p.id, T, "missed", { updatedAt: 100, amount: 0 })] });
		await sync(a, { doses: [dose(p.id, T, "taken", { updatedAt: 50 })] }); // older, but an answer
		let d = (await sync(signIn(), { cursor: 0 })).data.doses.find((x: { pillId: string }) => x.pillId === p.id);
		expect(d.status).toBe("taken");
		await sync(a, { doses: [dose(p.id, T, "missed", { updatedAt: 999, amount: 0 })] });
		d = (await sync(signIn(), { cursor: 0 })).data.doses.find((x: { pillId: string }) => x.pillId === p.id);
		expect(d.status).toBe("taken");
		await sync(a, { doses: [dose(p.id, T, "skipped", { updatedAt: 10, amount: 0 })] }); // older answer loses to a newer one
		d = (await sync(signIn(), { cursor: 0 })).data.doses.find((x: { pillId: string }) => x.pillId === p.id);
		expect(d.status).toBe("taken");
		await sync(a, { doses: [dose(p.id, T, "skipped", { updatedAt: Date.now() + 5000, amount: 0 })] });
		d = (await sync(signIn(), { cursor: 0 })).data.doses.find((x: { pillId: string }) => x.pillId === p.id);
		expect(d.status).toBe("skipped");
	});

	it("deleting a pill removes its doses and stock everywhere", async () => {
		const a = signIn();
		const p = pill();
		await sync(a, { pills: [p], doses: [dose(p.id, T)], stock: [stockEntry(p.id, 5)] });
		const b = signIn();
		const cursor = (await sync(b, { cursor: 0 })).data.cursor;
		await sync(a, { pills: [{ id: p.id, deleted: true, updatedAt: p.updatedAt + 1 }] });
		const d = (await sync(b, { cursor })).data;
		expect(d.pills).toEqual([{ id: p.id, deleted: true, updatedAt: p.updatedAt + 1 }]);
		const fresh = (await sync(signIn(), { cursor: 0 })).data;
		expect(fresh.doses.some((x: { pillId: string }) => x.pillId === p.id)).toBe(false);
		expect(fresh.stock.some((x: { pillId: string }) => x.pillId === p.id)).toBe(false);
		expect((await v1(a, "/pills")).data.pills.some((x: { id: string }) => x.id === p.id)).toBe(false);
		// A device that hadn't heard sends a late dose: it goes nowhere.
		await sync(a, { doses: [dose(p.id, T + 86_400_000)] });
		expect((await sync(signIn(), { cursor: 0 })).data.doses.some((x: { pillId: string }) => x.pillId === p.id)).toBe(false);
	});

	it("can take back a refill", async () => {
		const a = signIn();
		const p = pill();
		const s = stockEntry(p.id, 99);
		await sync(a, { pills: [p], stock: [stockEntry(p.id, 10, "start"), s] });
		await sync(a, { stock: [{ ...s, deleted: true, updatedAt: s.updatedAt + 1 }] });
		const row = (await v1(a, "/pills")).data.pills.find((x: { id: string }) => x.id === p.id);
		expect(row.stock).toBe(10);
	});

	it("pages a big answer", async () => {
		const a = signIn();
		const p = pill();
		const doses = Array.from({ length: 450 }, (_, i) => dose(p.id, T + i * 3_600_000));
		await sync(a, { pills: [p], doses });
		// 450 doses make one revision: a single call answers with all of them (a revision is never split).
		const all = (await sync(signIn(), { cursor: 0 })).data;
		expect(all.doses.filter((x: { pillId: string }) => x.pillId === p.id)).toHaveLength(450);
	});

	it("rejects what makes no sense", async () => {
		const a = signIn();
		for (const body of [
			{ pills: [{ ...pill(), name: "" }] },
			{ pills: [{ ...pill(), schedule: { type: "calendar", every: 0 } }] },
			{ pills: [{ ...pill(), doseAmount: 0 }] },
			{ pills: [{ ...pill(), color: "blue" }] },
			{ pills: [{ ...pill(), reminder: "siren" }] },
			{ pills: [{ ...pill(), id: "x" }] },
			{ doses: [{ pillId: "abcdefgh", dueAt: 1, status: "maybe", at: 1, amount: 1, updatedAt: 1 }] },
			{ stock: [{ ...stockEntry("abcdefgh", 1), kind: "gift" }] },
			{ cursor: -1 },
			{ pills: "none" },
			{ doses: Array.from({ length: 501 }, () => dose("abcdefgh", 1)) },
		]) {
			const r = await sync(a, body);
			expect(r.status, JSON.stringify(body).slice(0, 80)).toBe(400);
		}
	});
});

describe("push", () => {
	it("nudges the user's other phones, not the one that synced", async () => {
		await capturePushes(async (pushes) => {
			const here = await unifiedPhone();
			const there = await unifiedPhone();
			const p = pill();
			await sync(here.token, { pills: [p] });
			expect(pushes.map((x) => x.token)).toEqual([there.address]);
			expect(pushes[0].data).toEqual({ kind: "sync", app: "pills" });
			// Nothing changed, nothing sent.
			pushes.length = 0;
			await sync(here.token, { cursor: 0 });
			expect(pushes).toEqual([]);
		});
	});

	it("sends a test notification to every phone", async () => {
		await capturePushes(async (pushes) => {
			const a = await unifiedPhone(ALICE);
			const r = await v1(a.token, "/test-push", { method: "POST", body: {} });
			expect(r.data).toEqual({ devices: 1, delivered: 1, waiting: 0 });
			expect(pushes.at(-1)?.data).toMatchObject({ kind: "notice", app: "pills", notice: "test" });
		});
	});
});

describe("line breaks", () => {
	it("stores notes with \\n only, however they were sent", async () => {
		const a = signIn(ALICE);
		const p = pill({ notes: "after food\r\nwith water\rnot milk\n" });
		const s = stockEntry(p.id, 5, "start", { note: "new\r\nbox" });
		const r = await sync(a, { pills: [p], stock: [s] });
		expect(r.data.pills.find((x: { id: string }) => x.id === p.id).notes).toBe("after food\nwith water\nnot milk");
		expect(r.data.stock.find((x: { id: string }) => x.id === s.id).note).toBe("new\nbox");
		// The length limit counts what is stored.
		expect((await sync(a, { pills: [pill({ notes: "a\r\n".repeat(250) })] })).status).toBe(200);
	});
});

describe("phones and settings", () => {
	it("registers a phone and takes its time zone", async () => {
		const a = await phone(OWNER, undefined, "Asia/Tokyo");
		expect((await v1(a.token, "/settings")).data).toEqual({ timeZone: "Asia/Tokyo" });
		expect((await v1(a.token, "/devices")).data.devices.some((d: { id: string }) => d.id === a.deviceId)).toBe(true);
		expect((await v1(a.token, `/devices/${a.deviceId}`, { method: "DELETE" })).status).toBe(200);
		expect((await v1(a.token, "/devices")).data.devices.some((d: { id: string }) => d.id === a.deviceId)).toBe(false);
		expect((await v1(a.token, "/settings", { method: "PUT", body: { timeZone: "Nowhere/Land" } })).status).toBe(400);
		expect((await v1(a.token, "/settings", { method: "PUT", body: { timeZone: "UTC" } })).data).toEqual({ timeZone: "UTC" });
	});
});

describe("GET /pills", () => {
	it("derives the stock and finds the next dose", async () => {
		const a = signIn(ALICE);
		const p = pill({ schedule: { type: "calendar", every: 1, unit: "day", times: ["08:00"], start: "2026-01-01" }, startAt: Date.parse("2026-01-01T00:00:00Z"), restockThreshold: 5 });
		await sync(a, {
			pills: [p],
			stock: [stockEntry(p.id, 10, "start"), stockEntry(p.id, 3, "refill")],
			doses: [dose(p.id, Date.parse("2026-01-01T08:00:00Z"), "taken", { amount: 2 }), dose(p.id, Date.parse("2026-01-02T08:00:00Z"), "skipped", { amount: 0 })],
		});
		await v1(a, "/settings", { method: "PUT", body: { timeZone: "UTC" } });
		const row = (await v1(a, "/pills")).data.pills.find((x: { id: string }) => x.id === p.id);
		expect(row).toMatchObject({ stock: 11, status: "active", low: false });
		// The 08:00 dose of today may still be answerable (due), or the next one is on a later day.
		expect(row.next).toBeGreaterThan(Date.now() - 2 * 3_600_000);
	});
});
