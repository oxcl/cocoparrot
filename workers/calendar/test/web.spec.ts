// The web app's page and sign-in, and the calls it makes that phones do through /sync.
import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { BASE, event, phone, userPool, v1 } from "./helpers";

const nextUser = userPool(360);

/** The cookies a browser would hold for a session of the test user. */
const cookies = (token: string) => ({ cookie: `coco_at=${token}` });

describe("web pages", () => {
	it("sends a visitor to sign in, with a strict policy", async () => {
		const home = await SELF.fetch(`${BASE}/`, { redirect: "manual" });
		expect(home.status).toBe(302);
		expect(home.headers.get("location")).toBe("/login");

		const login = await SELF.fetch(`${BASE}/login`);
		expect(login.headers.get("content-security-policy")).toContain("script-src 'self';");
		// With no-referrer a browser posts forms with "Origin: null", and signing out is refused.
		expect(login.headers.get("referrer-policy")).toBe("same-origin");
		expect(await login.text()).not.toMatch(/<style|style=|<script(?![^>]* src="\/)/);
	});

	it("serves the app to a signed-in browser and signs it out", async () => {
		const { token } = await phone(nextUser());
		const home = await SELF.fetch(`${BASE}/`, { headers: cookies(token) });
		expect(await home.text()).toContain('<script type="module" src="/js/main.js">');

		const out = await SELF.fetch(`${BASE}/logout`, {
			method: "POST",
			redirect: "manual",
			headers: { ...cookies(token), origin: BASE, "sec-fetch-site": "same-origin", "content-type": "application/x-www-form-urlencoded" },
		});
		expect(out.status).toBe(302);
	});
});

describe("calendars and alerts over REST", () => {
	it("makes, changes and deletes a calendar", async () => {
		const { token } = await phone(nextUser());
		const made = await v1(token, "/calendars", { body: { name: "Family", color: "#0b8043" } });
		expect(made.status).toBe(200);
		expect(made.data).toMatchObject({ name: "Family", kind: "own", isDefault: false });

		const hidden = await v1(token, `/calendars/${made.data.id}`, { method: "PUT", body: { visible: false, isDefault: true } });
		expect(hidden.data).toMatchObject({ name: "Family", visible: false, isDefault: true });
		expect((await v1(token, `/calendars/${made.data.id}`, { method: "DELETE" })).status).toBe(409);

		const all = (await v1(token, "/calendars")).data.calendars;
		const other = all.find((c: any) => c.id !== made.data.id);
		expect((await v1(token, `/calendars/${other.id}`, { method: "DELETE" })).status).toBe(200);
		expect((await v1(token, "/calendars")).data.calendars).toHaveLength(1);
	});

	it("keeps alerts of one's own only for events that aren't ours", async () => {
		const { token, calendarId } = await phone(nextUser());
		const own = event(calendarId);
		await v1(token, "/sync", { body: { events: [own] } });
		expect((await v1(token, `/events/${own.id}/alerts`)).data).toEqual({ alerts: null });
		expect((await v1(token, `/events/${own.id}/alerts`, { method: "PUT", body: { alerts: [] } })).status).toBe(400);
	});
});
