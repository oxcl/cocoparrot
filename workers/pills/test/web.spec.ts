import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { BASE, NONE, OWNER, SOCKET, connect, dose, installationId, pill, register, signIn, sync, unique, v1 } from "./helpers";

async function login(): Promise<string> {
	const res = await SELF.fetch(`${BASE}/login`, {
		method: "POST",
		headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
		body: "username=owner&password=password",
		redirect: "manual",
	});
	expect(res.status).toBe(303);
	return res.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
}
const page = (cookie: string, path: string) => SELF.fetch(`${BASE}${path}`, { headers: { cookie }, redirect: "manual" });
const post = (cookie: string, path: string, form: Record<string, string>) =>
	SELF.fetch(`${BASE}${path}`, {
		method: "POST",
		headers: { cookie, origin: BASE, "content-type": "application/x-www-form-urlencoded" },
		body: new URLSearchParams(form).toString(),
		redirect: "manual",
	});

/** The form of a pill taken every hour starting now (so there is a dose to answer at once). */
const hourly = (name: string, extra: Record<string, string> = {}) => ({
	name,
	strength: "500 mg",
	form: "tablet",
	color: "#aa3366",
	icon: "💊",
	doseAmount: "1",
	notes: "with water",
	schedule: "interval",
	intEvery: "1",
	intUnit: "hours",
	intFrom: "taken",
	first: "",
	every: "1",
	unit: "day",
	time0: "08:00",
	stock: "3",
	threshold: "10",
	reminder: "alarm",
	snoozeMin: "10",
	nagEveryMin: "10",
	nagMax: "6",
	missedAfterMin: "120",
	...extra,
});

/** The next page, with what the change says on it. */
const said = async (cookie: string, res: Response) => {
	const note = res.headers.getSetCookie().find((c) => c.startsWith("note="))!.split(";")[0];
	return (await page(`${cookie}; ${note}`, res.headers.get("location")!)).text();
};
const idOf = (res: Response) => res.headers.get("location")!.split("/").pop()!;
const dueAtOf = (html: string, pillId: string) => Number(new RegExp(`name="pillId" value="${pillId}"[^>]*>\\s*<input[^>]*name="dueAt" value="(\\d+)"`).exec(html)![1]);

describe("web app", () => {
	it("sends signed-out visitors to the login page, and rejects a wrong password", async () => {
		const r = await SELF.fetch(`${BASE}/`, { redirect: "manual" });
		expect(r.status).toBe(302);
		expect(r.headers.get("location")).toBe("/login");
		const bad = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" }, body: "username=owner&password=nope" });
		expect(bad.status).toBe(401);
	});

	it("adds an ongoing pill, answers its dose, and counts the stock", async () => {
		const c = await login();
		const name = `Ongoing ${unique()}`;
		const add = await post(c, "/pills/new", hourly(name, { ongoing: "1", stock: "10", threshold: "9" }));
		expect(add.status).toBe(303);
		const id = idOf(add);

		// Today: the dose is due, with Taken and Skip.
		const home = await (await page(c, "/")).text();
		expect(home).toContain(name);
		expect(home).toContain("Due now");
		const dueAt = dueAtOf(home, id);

		expect((await post(c, "/doses/answer", { pillId: id, dueAt: String(dueAt), status: "taken" })).status).toBe(303);
		const detail = await (await page(c, `/pills/${id}`)).text();
		expect(detail).toContain("9 tablets left");
		expect(detail).toContain("Running low"); // 9 left is at the threshold of 9
		expect(await (await page(c, "/")).text()).toContain("Only 9 tablets left");

		// Answering twice is allowed (changing your mind) and does not take the stock down twice.
		await post(c, "/doses/answer", { pillId: id, dueAt: String(dueAt), status: "skipped" });
		expect(await (await page(c, `/pills/${id}`)).text()).toContain("10 tablets left");

		// A refill and a count.
		await post(c, `/pills/${id}/refill`, { bought: "30" });
		expect(await (await page(c, `/pills/${id}`)).text()).toContain("40 tablets left");
		await post(c, `/pills/${id}/count`, { counted: "12" });
		const after = await (await page(c, `/pills/${id}`)).text();
		expect(after).toContain("12 tablets left");
		expect(after).toContain("Counted");

		// The history lists the dose.
		expect(await (await page(c, "/history")).text()).toContain(name);
	});

	it("archives a temporary pill when its stock runs out", async () => {
		const c = await login();
		const name = `Cold ${unique()}`;
		const id = idOf(await post(c, "/pills/new", hourly(name, { stock: "1" }))); // "ongoing" left out: temporary
		const pill = (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		expect(pill).toMatchObject({ restockThreshold: null, status: "active", stock: 1 });

		const dueAt = dueAtOf(await (await page(c, "/")).text(), id);
		await post(c, "/doses/answer", { pillId: id, dueAt: String(dueAt), status: "taken" });
		const after = (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		expect(after).toMatchObject({ status: "archived", stock: 0, next: null });
		expect(await (await page(c, `/pills/${id}`)).text()).toContain("Archived");
		// An archived pill can't be answered.
		expect((await post(c, "/doses/answer", { pillId: id, dueAt: String(dueAt), status: "taken" })).status).toBe(303); // refused, and says so on the next page
		// Bring it back from the archive, then delete it.
		await post(c, `/pills/${id}/archive`, { archived: "" });
		expect((await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id).status).toBe("active");
		expect((await post(c, `/pills/${id}/delete`, {})).status).toBe(303);
		expect((await v1(signIn(OWNER), "/pills")).data.pills.some((p: { id: string }) => p.id === id)).toBe(false);
	});

	it("skipping takes nothing from the stock, and a temporary pill is kept", async () => {
		const c = await login();
		const id = idOf(await post(c, "/pills/new", hourly(`Skip ${unique()}`, { stock: "1" })));
		const dueAt = dueAtOf(await (await page(c, "/")).text(), id);
		await post(c, "/doses/answer", { pillId: id, dueAt: String(dueAt), status: "skipped" });
		const row = (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		expect(row).toMatchObject({ status: "active", stock: 1 });
	});

	it("changes a schedule from the form: the schedule starts afresh", async () => {
		const c = await login();
		const id = idOf(await post(c, "/pills/new", hourly(`Edit ${unique()}`, { ongoing: "1" })));
		const before = (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		await new Promise((r) => setTimeout(r, 5));
		const r = await post(c, `/pills/${id}/edit`, hourly("Renamed", { ongoing: "1", schedule: "calendar", time0: "07:30", time3: "21:00", every: "2", unit: "week" }));
		expect(r.status).toBe(303);
		const row = (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		expect(row.name).toBe("Renamed");
		expect(row.schedule).toMatchObject({ type: "calendar", every: 2, unit: "week", times: ["07:30", "21:00"] });
		expect(row.startAt).toBeGreaterThan(before.startAt);
	});

	it("explains what is wrong with a form", async () => {
		const c = await login();
		const bad = await post(c, "/pills/new", hourly("", { ongoing: "1" }));
		expect(bad.status).toBe(400);
		expect(await bad.text()).toContain("Name must be");
		expect((await post(c, "/pills/new", hourly("Zero", { stock: "0" }))).status).toBe(400); // temporary without stock
		expect((await post(c, "/pills/new", hourly("Bad times", { schedule: "calendar", time0: "noon", ongoing: "1" }))).status).toBe(400);
		expect((await post(c, "/doses/answer", { pillId: "doesnotexist", dueAt: "1", status: "taken" })).headers.getSetCookie().join()).toContain("error");
	});

	it("shows and saves settings", async () => {
		const c = await login();
		expect(await (await page(c, "/settings")).text()).toContain("Time zone");
		const r = await post(c, "/settings", { timeZone: "Europe/Berlin" });
		expect(r.headers.get("location")).toBe("/settings");
		expect(await said(c, r)).toContain("Changes saved");
		const bad = await post(c, "/settings", { timeZone: "Nowhere/Land" });
		expect(bad.status).toBe(400);
		expect(await bad.text()).toContain("not a time zone");
	});

	it("shows how each phone is reached, and the result of a test notification", async () => {
		const c = await login();
		expect(await (await page(c, "/settings")).text()).toContain("No phone yet");
		expect(await said(c, await post(c, "/settings/test-push", {}))).toContain("No phone can be reached yet");
		await register(signIn(OWNER), { installationId: installationId(), push: NONE });
		const here = signIn(OWNER);
		await register(here, { installationId: installationId(), push: SOCKET });
		const html = await (await page(c, "/settings")).text();
		expect(html).toContain("Checks now and then");
		expect(html).toContain("Always connected");
		expect(await said(c, await post(c, "/settings/test-push", {}))).toContain("1 phone gets it when it connects");
		const { ws } = await connect(here);
		expect(await said(c, await post(c, "/settings/test-push", {}))).toContain("Reached 1 of 1 phone");
		ws.close();
	});

	it("keeps what was typed when a form is refused, on a new pill and on an edit", async () => {
		const c = await login();
		const bad = await post(c, "/pills/new", hourly("Typed", { ongoing: "1", notes: "keep me", intEvery: "0" }));
		expect(bad.status).toBe(400);
		const html = await bad.text();
		expect(html).toMatch(/value="Typed"[\s\S]*keep me/);
		expect(html).toContain("from 5 minutes to 7 days");
		const id = idOf(await post(c, "/pills/new", hourly("Fine", { ongoing: "1" })));
		const edit = await post(c, `/pills/${id}/edit`, hourly("Changed", { ongoing: "1", schedule: "calendar", time0: "noon" }));
		expect(edit.status).toBe(400);
		expect(await edit.text()).toContain('value="Changed"');
		expect((await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id).name).toBe("Fine");
	});

	it("sorts the times, and an edit that leaves the schedule alone doesn't restart it", async () => {
		const c = await login();
		const r = await post(c, "/pills/new", hourly(`Times ${unique()}`, { ongoing: "1", schedule: "calendar", time0: "20:00", time1: "", time2: "08:00" }));
		const row = async (id: string) => (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id);
		expect((await row(idOf(r))).schedule.times).toEqual(["08:00", "20:00"]);

		const id = idOf(await post(c, "/pills/new", hourly("Interval", { ongoing: "1" })));
		const before = await row(id);
		const first = /name="first"[^>]*value="([^"]+)"/.exec(await (await page(c, `/pills/${id}/edit`)).text())![1];
		await post(c, `/pills/${id}/edit`, hourly("Interval renamed", { ongoing: "1", first }));
		expect(await row(id)).toMatchObject({ name: "Interval renamed", startAt: before.startAt, schedule: before.schedule });
	});

	it("escapes what a person typed, and searches the pills", async () => {
		const c = await login();
		const tag = unique();
		const id = idOf(await post(c, "/pills/new", hourly(`<img src=x> ${tag}`, { ongoing: "1", notes: "</textarea><script>1</script>" })));
		for (const path of ["/", "/pills", `/pills/${id}`, `/pills/${id}/edit`]) {
			const html = await (await page(c, path)).text();
			expect(html).toContain("&lt;img src=x&gt;");
			expect(html).not.toContain("<img src=x>");
			expect(html).not.toContain("<script>1");
		}
		const found = await (await page(c, `/pills?q=${tag}`)).text();
		expect(found).toContain(`/pills/${id}`);
		expect(await (await page(c, "/pills?q=nothinglikethis")).text()).toContain("No pill matches");
	});

	it("returns to the page a dose was answered on, never to another site", async () => {
		const c = await login();
		const id = idOf(await post(c, "/pills/new", hourly(`Back ${unique()}`, { ongoing: "1" })));
		const dueAt = String(dueAtOf(await (await page(c, "/")).text(), id));
		const answer = async (back: string) => (await post(c, "/doses/answer", { pillId: id, dueAt, status: "taken", back })).headers.get("location");
		expect(await answer(`/pills/${id}`)).toBe(`/pills/${id}`);
		expect(await answer("//evil.example")).toBe("/");
	});

	it("asks what one dose is called only for another kind, and says so when it is missing", async () => {
		const c = await login();
		const units = async (extra: Record<string, string>) => {
			const id = idOf(await post(c, "/pills/new", hourly(`Unit ${unique()}`, { ongoing: "1", ...extra })));
			return (await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id).doseUnit;
		};
		expect(await units({ form: "liquid", doseUnit: "puff" })).toBe("ml");
		expect(await units({ form: "other", doseUnit: "puff" })).toBe("puff");
		expect((await post(c, "/pills/new", hourly("No unit", { ongoing: "1", form: "other" }))).status).toBe(400);
	});

	it("stores the notes a browser sends with \\n line breaks", async () => {
		const c = await login();
		const id = idOf(await post(c, "/pills/new", hourly(`Lines ${unique()}`, { ongoing: "1", notes: "after food\r\nwith water" })));
		expect((await v1(signIn(OWNER), "/pills")).data.pills.find((p: { id: string }) => p.id === id).notes).toBe("after food\nwith water");
	});

	it("pages the history without losing doses that share a due time", async () => {
		const c = await login();
		// Three pills due at the same 34 times, later than every other dose: 102 rows, so the first page ends inside a time.
		const first = Date.parse("2030-01-01T08:00:00Z");
		// Archived, so that nothing is added as missed.
		const pills = [1, 2, 3].map(() => pill({ archivedAt: Date.now() }));
		const doses = pills.flatMap((p) => Array.from({ length: 34 }, (_, i) => dose(p.id, first + i * 86_400_000)));
		expect((await sync(signIn(OWNER), { pills, doses })).status).toBe(200);
		const rows = (html: string) => pills.map((p) => html.split(`>${p.name}<`).length - 1).reduce((a, b) => a + b);
		const newest = await (await page(c, "/history")).text();
		expect(rows(newest)).toBe(100);
		const older = /href="(\/history\?before=[^"]+)"/.exec(newest)![1];
		expect(rows(await (await page(c, older)).text())).toBe(2);
		await sync(signIn(OWNER), { pills: pills.map((p) => ({ id: p.id, deleted: true, updatedAt: Date.now() + 1 })) });
	});

	it("serves its style and script itself and allows nothing inline", async () => {
		const c = await login();
		const r = await page(c, "/pills/new");
		expect(r.headers.get("content-security-policy")).toContain("style-src 'self'");
		expect(r.headers.get("referrer-policy")).toBe("same-origin");
		const html = await r.text();
		expect(html).not.toContain("style=");
		expect(html).not.toContain("<style");
		const css = /href="(\/ui\/[^"]+coco\.css)"/.exec(html)![1];
		expect((await SELF.fetch(`${BASE}${css}`)).headers.get("content-type")).toContain("text/css");
	});
});
