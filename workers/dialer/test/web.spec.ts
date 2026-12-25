import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { BASE, mobile, OWNER, signIn, unique, v1 } from "./helpers";

const FORM = { origin: BASE, "content-type": "application/x-www-form-urlencoded" };

async function login(): Promise<string> {
	const res = await SELF.fetch(`${BASE}/login`, { method: "POST", headers: FORM, body: "username=owner&password=password", redirect: "manual" });
	expect(res.status).toBe(303);
	return res.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
}
const text = async (cookie: string, path: string) => (await SELF.fetch(BASE + path, { headers: { cookie } })).text();
const post = (cookie: string, path: string, form: Record<string, string> | [string, string][], headers = {}) =>
	SELF.fetch(BASE + path, { method: "POST", headers: { cookie, ...FORM, ...headers }, body: new URLSearchParams(form).toString(), redirect: "manual" });
const add = async (cookie: string, form: Record<string, string>) => {
	const res = await post(cookie, "/contacts/new", form);
	expect(res.status, await res.clone().text()).toBe(303);
	return res.headers.get("location")!;
};

describe("signing in", () => {
	it("sends signed-out visitors to the sign-in page, and rejects a wrong password", async () => {
		const r = await SELF.fetch(`${BASE}/`, { redirect: "manual" });
		expect([r.status, r.headers.get("location")]).toEqual([302, "/login"]);
		const bad = await post("", "/login", { username: "owner", password: "nope" });
		expect(bad.status).toBe(401);
		expect(await bad.text()).toContain("Wrong username or password");
	});

	it("refuses a form sent by another site", async () => {
		expect((await post(await login(), "/contacts/new", { name: "Evil" }, { origin: "https://evil.test" })).status).toBe(403);
	});
});

describe("contacts", () => {
	it("adds, shows, edits and deletes one through the forms", async () => {
		const c = await login();
		const name = `Web ${unique()}`;
		const at = await add(c, { name, company: "Bakery", phone0: "+374 77 123456", phoneLabel0: "Work", email0: "a@b.am", emailLabel0: "Home", notes: "one\r\ntwo", starred: "1" });
		const page = await text(c, at);
		for (const s of [name, "Bakery", 'href="tel:+374%2077%20123456"', "Work", 'href="mailto:a@b.am"', "one\ntwo"]) expect(page).toContain(s);

		const form = await text(c, `${at}/edit`);
		expect(form).toContain('value="+374 77 123456"');
		await post(c, `${at}/edit`, { name: `${name} 2`, phone0: "", phoneLabel0: "Work", phone1: "077 2", phoneLabel1: "Mobile" });
		const id = at.split("/")[2];
		expect((await v1(signIn(OWNER), `/contacts/${id}`)).data).toMatchObject({ name: `${name} 2`, company: "", phones: [mobile("077 2")], emails: [], notes: "" });

		expect((await post(c, `${at}/delete`, {})).status).toBe(303);
		expect((await SELF.fetch(BASE + at, { headers: { cookie: c } })).status).toBe(404);
	});

	it("asks for one more number without losing what was typed", async () => {
		const res = await post(await login(), "/contacts/new", { name: "Typed", phone0: "077 1", phoneLabel0: "Home", email0: "", emailLabel0: "Home", do: "phone" });
		const page = await res.text();
		expect(res.status).toBe(200);
		for (const s of ["Typed", 'value="077 1"', 'name="phone1"']) expect(page).toContain(s);
		expect(page).not.toContain('name="phone2"');
	});

	it("says what is missing and keeps what was typed", async () => {
		const res = await post(await login(), "/contacts/new", { name: "", notes: "Met at the station" });
		expect(res.status).toBe(400);
		const page = await res.text();
		expect(page).toContain("Give the contact a name");
		expect(page).toContain("Met at the station");
	});

	it("escapes what is in a contact", async () => {
		const c = await login();
		const page = await text(c, await add(c, { name: "<script>alert(1)</script>", phone0: `1"><img src=x>`, phoneLabel0: "Mobile" }));
		expect(page).not.toContain("<script>alert");
		expect(page).not.toContain("<img src=x");
	});

	it("finds by name, and by a number however it is written", async () => {
		const c = await login();
		const [a, b] = [`Élan ${unique()}`, `Other ${unique()}`];
		await add(c, { name: a, phone0: "+374 99-55-44-33", phoneLabel0: "Mobile" });
		await add(c, { name: b });
		for (const q of ["elan", "099 554433"]) {
			const page = await text(c, `/?q=${encodeURIComponent(q)}`);
			expect(page).toContain(a);
			expect(page).not.toContain(b);
		}
	});

	it("stars and deletes the selected ones", async () => {
		const c = await login();
		const ats = [await add(c, { name: `S1 ${unique()}` }), await add(c, { name: `S2 ${unique()}` })];
		const ids = ats.map((a) => ["ids", a.split("/")[2]] as [string, string]);
		await post(c, "/contacts/chosen", [...ids, ["do", "star"]]);
		const t = signIn(OWNER);
		for (const [, id] of ids) expect((await v1(t, `/contacts/${id}`)).data.starred).toBe(true);
		await post(c, "/contacts/chosen", [...ids, ["do", "delete"]]);
		for (const [, id] of ids) expect((await v1(t, `/contacts/${id}`)).status).toBe(404);
	});
});
