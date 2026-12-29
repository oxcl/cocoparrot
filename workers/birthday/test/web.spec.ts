import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { BASE, birthday, BOB, OWNER, signIn, unique, v1 } from "./helpers";

const FORM = { origin: BASE, "content-type": "application/x-www-form-urlencoded" };

async function login(): Promise<string> {
	const res = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: FORM, body: "username=owner&password=password", redirect: "manual" });
	expect(res.status).toBe(303);
	return res.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
}
const page = (cookie: string, path: string) => SELF.fetch(`${BASE}${path}`, { headers: { cookie }, redirect: "manual" });
/** The page's HTML, with the spaces that keep a date on one line read as spaces. */
const text = async (cookie: string, path: string) => (await (await page(cookie, path)).text()).replaceAll("\u00a0", " ");
const post = (cookie: string, path: string, form: Record<string, string> | [string, string][], headers = {}) =>
	SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { cookie, ...FORM, ...headers }, body: new URLSearchParams(form).toString(), redirect: "manual" });
/** As the script posts: it wants a status, not a page. */
const background = (cookie: string, path: string, form: Record<string, string>) => post(cookie, path, form, { accept: "application/json" });

/** Follows a form that was accepted, as the browser does: with the note about what was done. */
async function follow(cookie: string, res: Response): Promise<string> {
	expect(res.status, await res.clone().text()).toBe(303);
	const note = res.headers.getSetCookie().find((c) => c.startsWith("note="))!.split(";")[0];
	return text(`${cookie}; ${note}`, res.headers.get("location")!);
}

/** A person added through the form; their address. */
async function add(cookie: string, form: Record<string, string>): Promise<string> {
	const res = await post(cookie, "/people/new", form);
	expect(res.status).toBe(303);
	return res.headers.get("location")!;
}
const born = (name: string, extra: Record<string, string> = {}) => ({ name, kind0: "birthday", day0: "14", month0: "gregorian-7", year0: "1990", ...extra });

describe("signing in", () => {
	it("sends signed-out visitors to the sign-in page, and rejects a wrong password", async () => {
		const r = await SELF.fetch(`${BASE}/`, { redirect: "manual" });
		expect(r.status).toBe(302);
		expect(r.headers.get("location")).toBe("/login");
		const bad = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: FORM, body: "username=owner&password=nope" });
		expect(bad.status).toBe(401);
		const again = await bad.text();
		expect(again).toContain("Wrong username or password");
		expect(again).toContain('value="owner"');
		expect(again).not.toContain("nope");
	});

	it("tells the script that the session is over", async () => {
		const r = await background("", "/settings", {});
		expect([r.status, await r.json()]).toEqual([401, { error: expect.stringContaining("signed out") }]);
	});

	it("refuses a form sent by another site", async () => {
		const r = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: { ...FORM, origin: "https://evil.test" }, body: "username=owner&password=password", redirect: "manual" });
		expect(r.status).toBe(403);
	});
});

describe("every page", () => {
	it("allows only its own files and is not stored", async () => {
		const res = await page(await login(), "/");
		expect(res.headers.get("content-security-policy")).toMatch(/default-src 'none'.*script-src 'self'.*frame-ancestors 'none'/);
		expect(res.headers.get("content-security-policy")).not.toContain("unsafe");
		expect(res.headers.get("cache-control")).toBe("no-store");
		// With no referrer at all browsers send "Origin: null" with our own forms, which are then refused.
		expect(res.headers.get("referrer-policy")).toBe("same-origin");
	});

	it("finds its stylesheet without a sign-in", async () => {
		const css = /href="(\/ui\/[^"]+\.css)"/.exec(await (await SELF.fetch(`${BASE}/login`)).text())![1];
		const res = await SELF.fetch(BASE + css);
		expect(res.status).toBe(200);
		expect(res.headers.get("cache-control")).toContain("immutable");
	});

	it("answers a wrong address with a page, and with JSON under /api", async () => {
		const c = await login();
		const res = await page(c, "/nothing");
		expect(res.status).toBe(404);
		expect(await res.text()).toContain("There is no such page.");
		expect((await page(c, "/people/nobody")).status).toBe(404);
		expect((await page(c, "/api/v1/nothing")).headers.get("content-type")).toContain("json");
	});
});

describe("people", () => {
	it("adds, opens, edits and deletes a person through the forms", async () => {
		const c = await login();
		const name = `Web ${unique()}`;
		const at = await add(c, born(name, { starred: "1", notes: "one\r\ntwo" }));
		expect(await text(c, "/")).toContain(name);
		const person = await text(c, at);
		expect(person).toContain("Born 14 July 1990 · 23 Tir 1369");
		expect(person).toContain("one\ntwo");
		const edit = await text(c, `${at}/edit`);
		expect(edit).toMatch(/name="day0"[^>]*value="14"/);
		expect(edit).toContain('<option value="gregorian-7" selected="">July</option>');
		const saved = await post(c, `${at}/edit`, { name: `${name} 2`, kind0: "other", label0: "Visa", day0: "2", month0: "gregorian-1" });
		expect(await follow(c, saved)).toContain("Saved");
		const after = await text(c, at);
		expect(after).toContain(`${name} 2`);
		expect(after).toContain("Visa");
		expect((await post(c, `${at}/delete`, {})).status).toBe(303);
		expect(await text(c, "/")).not.toContain(name);
	});

	it("keeps the link to the phone's contact when a person is edited", async () => {
		const c = await login();
		const contactKey = unique();
		const { data } = await v1(signIn(OWNER), "/people", { method: "POST", body: birthday("Linked", 3, 4, { contactKey }) });
		expect((await post(c, `/people/${data.id}/edit`, born("Linked again"))).status).toBe(303);
		expect((await v1(signIn(OWNER), `/people/${data.id}`)).data).toMatchObject({ name: "Linked again", contactKey });
	});

	it("shows a Shamsi date first in its own calendar", async () => {
		const c = await login();
		const at = await add(c, { name: `Shamsi ${unique()}`, kind0: "birthday", month0: "jalali-9", day0: "۳۰", year0: "۱۳۷۰" });
		expect(await text(c, at)).toContain("Born 30 Azar 1370 · 21 December 1991");
		expect(await text(c, "/")).toMatch(/30 Azar · \d+ \w+/);
	});

	it("keeps what was typed when something is wrong, and says what", async () => {
		const c = await login();
		const wrong = async (form: Record<string, string>) => {
			const r = await post(c, "/people/new", form);
			expect(r.status).toBe(400);
			return r.text();
		};
		const feb = await wrong(born("Kept & safe", { day0: "31", month0: "gregorian-2", notes: "kept too" }));
		expect(feb).toContain("February has no day 31.");
		expect(feb).toContain(">Kept &amp; safe</textarea>");
		expect(feb).toContain("kept too");
		expect(await wrong(born("x", { kind0: "other" }))).toContain("Say what this date is.");
		expect(await wrong(born("x", { year0: "19x" }))).toContain("That is not a year.");
		expect(await wrong(born("x", { month0: "" }))).toContain("Choose a month.");
		expect(await wrong(born("x", { month0: "constructor-1" }))).toContain("Choose a month.");
		expect(await wrong({ name: " ", kind0: "birthday" })).toContain("Give the person a name. Add a day and a month.");
		expect(await wrong(born("x", { kind1: "birthday", day1: "31", month1: "jalali-12" }))).toContain("Date 2: Esfand has no day 31.");
		expect(await wrong(born("x", { kind1: "birthday", day1: "14", month1: "gregorian-7" }))).toContain("The same date is listed twice");
	});

	it("adds and removes dates in the form without saving", async () => {
		const c = await login();
		const name = `Draft ${unique()}`;
		const added = await post(c, "/people/new", { ...born(name), do: "add" });
		expect(added.status).toBe(200);
		const two = await added.text();
		expect(two).toContain('id="date-2"');
		expect(two).toContain(`>${name}</textarea>`);
		expect(two).toMatch(/name="day0"[^>]*value="14"/);
		expect(two).not.toContain('role="alert"');
		const one = await (await post(c, "/people/new", { ...born(name), kind1: "anniversary", day1: "3", month1: "gregorian-5", do: "remove-0" })).text();
		expect(one).not.toContain('name="day1"');
		expect(one).toMatch(/name="day0"[^>]*value="3"/);
		expect(await text(c, "/")).not.toContain(name);
	});

	it("reads a name typed over two lines as one", async () => {
		const c = await login();
		const n = unique();
		const at = await add(c, born(`Two\r\nlines ${n}`, { kind0: "other", label0: "Passport\nrenewal" }));
		expect((await v1(signIn(OWNER), at)).data).toMatchObject({ name: `Two lines ${n}`, events: [{ label: "Passport renewal" }] });
	});

	it("leaves out a date that was added and not filled in", async () => {
		const c = await login();
		const at = await add(c, born(`Spare ${unique()}`, { kind1: "birthday", day1: "", month1: "", year1: "" }));
		expect((await v1(signIn(OWNER), at)).data.events).toHaveLength(1);
	});

	it("stars from the list, with and without the script", async () => {
		const c = await login();
		const name = `Star ${unique()}`;
		const at = await add(c, born(name));
		expect(await text(c, "/starred")).not.toContain(name);
		expect((await background(c, `${at}/star`, { starred: "1" })).status).toBe(204);
		expect(await text(c, "/starred")).toContain(name);
		expect((await post(c, `${at}/star`, { starred: "", back: "/starred?q=a" })).headers.get("location")).toBe("/starred?q=a");
		expect((await post(c, `${at}/star`, { starred: "", back: "https://evil.test/" })).headers.get("location")).toBe("/");
		expect(await text(c, "/starred")).not.toContain(name);
		expect((await background(c, "/people/nobody/star", { starred: "1" })).status).toBe(404);
	});

	it("finds people by name, note and month, whatever the accents or the script", async () => {
		const c = await login();
		const name = `Zoë ${unique()}`;
		await add(c, born(name, { notes: "likes cardamom" }));
		for (const q of ["zoe", "CARDAMOM", "july zoe", "tir", "تیر"]) expect(await text(c, `/?q=${encodeURIComponent(q)}`), q).toContain(name);
		expect(await text(c, "/?q=zoe+nobody")).toContain("Nobody here matches");
	});

	it("gives every date a line of its own, and all of them on the person's page", async () => {
		const c = await login();
		const n = unique();
		const at = await add(c, born(`Two ${n}`, { kind1: "death", day1: "3", month1: "gregorian-5", year1: "2020" }));
		const list = async (q: string) => (await text(c, `/?q=${encodeURIComponent(q)}`)).split('<li class="pick-item').slice(1).map((li) => li.split("</li>")[0]);
		expect(await list(n)).toHaveLength(2);
		expect((await list(`${n} passed`)).map((li) => li.includes("Passed away") && !li.includes("Birthday"))).toEqual([true]);
		const person = await text(c, at);
		expect(person).toContain("Born 14 July 1990");
		expect(person).toContain("Since 3 May 2020");
	});

	it("plans presents on a person's page, and saving the form keeps them", async () => {
		const c = await login();
		const name = `Gifted ${unique()}`;
		const at = await add(c, born(name));
		expect(await follow(c, await post(c, `${at}/presents`, { present: "a blue\r\nscarf", back: at }))).toContain("Present added");
		await post(c, `${at}/presents`, { present: "tea & cups" });
		const empty = await post(c, `${at}/presents`, { present: " " });
		expect(empty.status).toBe(400);
		expect(await empty.text()).toContain("A present needs a text");
		expect((await post(c, `${at}/edit`, born(name, { notes: "x" }))).status).toBe(303);
		const list = await text(c, `/?q=${encodeURIComponent(`${name} scarf`)}`);
		expect(list).toContain("Present: a blue scarf");
		await post(c, `${at}/presents/remove`, { present: "tea & cups" });
		const person = await text(c, at);
		expect(person).toContain("a blue scarf");
		expect(person).not.toContain("tea &amp; cups");
		expect((await post(c, "/people/nobody/presents", { present: "x" })).status).toBe(404);
	});

	it("shows nobody else's people", async () => {
		const { data } = await v1(signIn(BOB), "/people", { method: "POST", body: birthday("Bob's friend", 3, 4) });
		const c = await login();
		for (const path of [`/people/${data.id}`, `/people/${data.id}/edit`]) expect((await page(c, path)).status).toBe(404);
		expect((await post(c, `/people/${data.id}/edit`, born("Mine"))).status).toBe(404);
		for (const path of ["star", "delete"]) expect((await background(c, `/people/${data.id}/${path}`, { starred: "1" })).status).toBe(404);
		for (const what of ["star", "delete"]) await post(c, "/people/chosen", { ids: data.id, do: what });
		expect((await v1(signIn(BOB), `/people/${data.id}`)).data).toMatchObject({ name: "Bob's friend", starred: false });
	});
});

describe("several people at once", () => {
	it("are starred, unstarred and deleted", async () => {
		const c = await login();
		const n = unique();
		const [a, b, other] = await Promise.all(["a", "b", "c"].map((x) => add(c, born(`${x} ${n}`))));
		const chosen = (what: string, back = "/") => post(c, "/people/chosen", [["ids", a.split("/")[2]], ["ids", b.split("/")[2]], ["back", back], ["do", what]]);
		const starred = async () => (await v1(signIn(OWNER), "/people")).data.people.filter((p: { name: string; starred: boolean }) => p.name.endsWith(n) && p.starred).length;
		expect(await follow(c, await chosen("star"))).toContain("Starred 2 people");
		expect(await starred()).toBe(2);
		expect((await chosen("unstar", `/?q=${n}`)).headers.get("location")).toBe(`/?q=${n}`);
		expect(await starred()).toBe(0);
		// The open person is gone, so the page is the list.
		expect((await chosen("delete", a)).headers.get("location")).toBe("/");
		expect((await page(c, a)).status).toBe(404);
		expect((await page(c, other)).status).toBe(200);
		expect(await env.DB.prepare("SELECT COUNT(*) FROM birthday_events WHERE person_id = ?").bind(b.split("/")[2]).first("COUNT(*)")).toBe(0);
		expect((await background(c, "/people/chosen", { do: "star" })).status).toBe(400);
	});
});

describe("settings", () => {
	it("saves, and says why it doesn't", async () => {
		const c = await login();
		const good = { timeZone: "Europe/Berlin", notifyHours: "8", daysBefore: "4" };
		expect((await background(c, "/settings", good)).status).toBe(204);
		const settings = await follow(c, await post(c, "/settings", good));
		expect(settings).toMatch(/value="8" checked/);
		expect(settings).toMatch(/value="4" selected/);
		expect(settings).toMatch(/value="Europe\/Berlin" selected/);
		const refused = async (form: Record<string, string>) => {
			const r = await background(c, "/settings", form);
			expect(r.status).toBe(400);
			return (await r.json<{ error: string }>()).error;
		};
		expect(await refused({ ...good, timeZone: "Nowhere/Land" })).toContain("must be an IANA time zone");
		expect(await refused({ timeZone: "Europe/Berlin", daysBefore: "2" })).toBe("Choose 1 to 5 hours");
	});
});
