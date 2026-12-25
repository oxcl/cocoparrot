import { env } from "cloudflare:test";
import { exports } from "cloudflare:workers";
import type { BirthdayServiceMethods } from "@coco/calendar-sdk";
import { describe, expect, it } from "vitest";
import type { AppEnv } from "../src/lib";
import { createPerson, deletePeople, setStarred } from "../src/people";
import { updateSettings } from "../src/settings";
import { ALICE, MALLORY, OWNER, signIn, unique } from "./helpers";

const appEnv = env as unknown as AppEnv;
/** Over RPC, as the calendar worker calls it. */
const service = exports.BirthdayService as unknown as BirthdayServiceMethods;
const add = (userId: number, name: string) =>
	createPerson(appEnv, userId, {
		name,
		starred: false,
		contactKey: null,
		notes: "private note",
		presents: ["a scarf"],
		events: [
			{ kind: "birthday", label: "", calendar: "jalali", month: 4, day: 23, year: 1369 },
			{ kind: "other", label: "Passport", calendar: "gregorian", month: 2, day: 29, year: null },
		],
	});

describe("BirthdayService.dates", () => {
	it("gives every date of the user's own people, in its own calendar", async () => {
		const name = `Rpc ${unique()}`;
		const mine = await add(OWNER, name);
		const other = await add(ALICE, name);
		await updateSettings(appEnv, OWNER, { notifyHours: [9, 18], daysBefore: 3 });
		const dates = await service.dates(OWNER);
		const reminders = [{ daysBefore: 0, hour: 9 }, { daysBefore: 0, hour: 18 }];
		expect(dates.filter((d) => d.name === name)).toEqual([
			{ id: expect.any(String), personId: mine.id, name, kind: "other", label: "Passport", calendar: "gregorian", month: 2, day: 29, year: null, presents: [], reminders },
			{ id: expect.any(String), personId: mine.id, name, kind: "birthday", label: "", calendar: "jalali", month: 4, day: 23, year: 1369, presents: ["a scarf"], reminders },
		]);
		expect((await service.dates(ALICE)).filter((d) => d.name === name).map((d) => d.personId)).toEqual([other.id, other.id]);

		// Presents are for birthdays and anniversaries; a star brings the days ahead.
		await setStarred(appEnv, OWNER, [mine.id], true);
		expect((await service.dates(OWNER)).find((d) => d.personId === mine.id)!.reminders).toEqual([{ daysBefore: 3, hour: 9 }, { daysBefore: 3, hour: 18 }, ...reminders]);
		await updateSettings(appEnv, OWNER, { daysBefore: 0 });
		expect((await service.dates(OWNER)).find((d) => d.personId === mine.id)!.reminders).toEqual(reminders);

		await deletePeople(appEnv, OWNER, [mine.id]);
		expect((await service.dates(OWNER)).some((d) => d.personId === mine.id)).toBe(false);
	});

	it("is empty for users without the app, disabled or unknown, even when they have people stored", async () => {
		for (const id of [MALLORY, 999]) {
			await add(id, `Hidden ${unique()}`);
			expect(await service.dates(id)).toEqual([]);
		}
		const admin = (await env.AUTH.authenticate(signIn(OWNER)))!;
		const made = await env.AUTH.createUser(admin, { username: unique(), kind: "member", apps: ["birthday"] });
		if ("error" in made) throw new Error(made.error);
		await add(made.user.id, "Soon hidden");
		expect(await service.dates(made.user.id)).toHaveLength(2);
		await env.AUTH.updateUser(admin, made.user.id, { disabled: true });
		expect(await service.dates(made.user.id)).toEqual([]);
	});
});
