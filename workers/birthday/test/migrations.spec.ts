import { applyD1Migrations, env } from "cloudflare:test";
import { expect, it } from "vitest";

/** An empty database with the migrations before `name`, and all of them. */
async function before(name: string) {
	const all = (env as unknown as { TEST_MIGRATIONS: Parameters<typeof applyD1Migrations>[1] }).TEST_MIGRATIONS;
	const tables = await env.DB.prepare("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '_cf_%'").all<{ name: string }>();
	await env.DB.batch(tables.results.map((t) => env.DB.prepare(`DROP TABLE "${t.name}"`)));
	await applyD1Migrations(env.DB, all.filter((m) => m.name < name));
	return all;
}

it("0005 keeps every date and takes the day someone passed away", async () => {
	const all = await before("0005");
	const add = (id: string, kind: string) => env.DB.prepare("INSERT INTO events (id, person_id, user_id, kind, label, calendar, month, day, year) VALUES (?, 'p', 1, ?, 'x', 'jalali', 4, 30, 1403)").bind(id, kind);
	await add("old", "other").run();
	await expect(add("new", "death").run()).rejects.toThrow();
	await applyD1Migrations(env.DB, all);
	await add("new", "death").run();
	const { results } = await env.DB.prepare("SELECT * FROM events ORDER BY id DESC").all();
	const row = { person_id: "p", user_id: 1, label: "x", calendar: "jalali", month: 4, day: 30, year: 1403 };
	expect(results).toEqual([{ id: "old", kind: "other", ...row }, { id: "new", kind: "death", ...row }]);
});

it("0007 keeps the settings, with the days ahead that Calendar can do", async () => {
	const all = await before("0007");
	await env.DB.batch([3, 30].map((days) => env.DB.prepare("INSERT INTO settings (user_id, time_zone, notify_hours, days_before, last_run_slot) VALUES (?1, 'UTC', '9,18', ?1, 'x')").bind(days)));
	await applyD1Migrations(env.DB, all);
	const { results } = await env.DB.prepare("SELECT * FROM settings ORDER BY user_id").all();
	expect(results).toEqual([
		{ user_id: 3, time_zone: "UTC", notify_hours: "9,18", days_before: 3 },
		{ user_id: 30, time_zone: "UTC", notify_hours: "9,18", days_before: 28 },
	]);
});
