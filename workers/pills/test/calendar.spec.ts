import { env } from "cloudflare:test";
import { exports } from "cloudflare:workers";
import type { PillsServiceMethods } from "@coco/calendar-sdk";
import { describe, expect, it } from "vitest";
import { ALICE, MALLORY, dose, pill, signIn, sync } from "./helpers";

const service = exports.PillsService as unknown as PillsServiceMethods;
const HOUR = 3_600_000;

describe("the doses for Coco Calendar", () => {
	it("has the past with what became of it, and what comes", async () => {
		const token = signIn(ALICE);
		const now = Date.now();
		const first = now - 12 * HOUR - 600_000;
		const p = pill({ name: "Ibuprofen", strength: "400 mg", notes: "with food", schedule: { type: "interval", everyMinutes: 360, from: "taken", first }, startAt: first, missedAfterMin: 60 });
		expect(await sync(token, { pills: [p], doses: [dose(p.id, first, "taken", { at: first + HOUR })] })).toMatchObject({ status: 200 });
		// Taken an hour late, so the next was due an hour later too: missed, as is the time after it still to come.
		const all = (await service.doses(ALICE, first, now + 12 * HOUR))!;
		const mine = all.doses.filter((d) => d.pillId === p.id);
		expect(mine.map((d) => [(d.dueAt - first) / HOUR, d.status])).toEqual([[0, "taken"], [7, "missed"], [13, "pending"], [19, "pending"]]);
		expect(mine[0]).toMatchObject({ pillId: p.id, dueAt: first, title: "Ibuprofen 400 mg", color: p.color, answeredAt: first + HOUR });
		expect(mine[0].notes).toMatch(/^Take .+ · with food$/);
		expect(mine[1].answeredAt).toBeNull();
	});

	it("is nothing for a user without the app", async () => {
		expect(await service.doses(MALLORY, 0, Date.now())).toBeNull();
	});

	it("tells Calendar when something changed, and only then", async () => {
		const token = signIn(ALICE);
		const before = await env.CALENDAR.told(ALICE);
		const p = pill();
		const { data } = await sync(token, { pills: [p] });
		expect(await env.CALENDAR.told(ALICE)).toBe(before + 1);
		await sync(token, { cursor: data.cursor });
		expect(await env.CALENDAR.told(ALICE)).toBe(before + 1);
	});
});
