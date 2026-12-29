import { env, SELF } from "cloudflare:test";
import { beforeAll, describe, expect, it, vi } from "vitest";
import type { CocoEnv } from "../src/env";
import { aiChoices, aiWorks, chooseAi, liveAccess } from "../src/ai";
import { saveAi } from "../src/apps";
import { dueAt, isDue } from "../src/cron";

const AT = "https://coco.test";
const PASSWORD = "a long enough test password";
const tokens: Record<string, string> = {};

const call = (path: string, init: { method?: string; app?: string; body?: unknown; headers?: Record<string, string> } = {}) =>
	SELF.fetch(path.startsWith("https:") ? path : AT + path, {
		method: init.method ?? (init.body === undefined ? "GET" : "POST"),
		redirect: "manual",
		headers: { ...(init.app && { Authorization: `Bearer ${tokens[init.app]}` }), ...(init.body !== undefined && { "Content-Type": "application/json" }), ...init.headers },
		...(init.body !== undefined && { body: JSON.stringify(init.body) }),
	});
const json = async <T = any>(res: Promise<Response>): Promise<T> => (await res).json() as Promise<T>;
const signIn = async (app: string) => (tokens[app] = (await json(call("/auth/v1/login", { body: { username: "owner", password: PASSWORD, app, client: { kind: "android", name: "Test" } } }))).accessToken);
const turn = (app: string, on: boolean, as = "cloud") => call(`/cloud/api/v1/apps/${app}`, { method: "PUT", app: as, body: { on } });

beforeAll(async () => {
	expect((await call("/auth/v1/setup", { body: { setupToken: "setup", username: "owner", password: PASSWORD } })).status).toBe(201);
	for (const app of ["cloud", "birthday", "calendar", "mail", "messenger", "jobs", "pills", "dialer"]) await signIn(app);
});

const bound = env as unknown as CocoEnv;

describe("the server", () => {
	it("starts with every app off, and turns them on without setting anything up", async () => {
		expect(await json(call("/birthday/api/v1/people", { app: "birthday" }))).toMatchObject({ error: "app_off" });
		expect((await turn("birthday", true)).status).toBe(200);
		expect((await call("/birthday/api/v1/people", { app: "birthday" })).status).toBe(200);
		expect((await json(call("/info", { app: "birthday" }))).apps).toMatchObject({ birthday: { on: true, address: `${AT}/birthday` }, jobs: { on: false } });
	});

	it("lets only the signed-in owner turn apps on", async () => {
		expect((await call("/cloud/api/v1/apps/jobs", { method: "PUT", body: { on: true } })).status).toBe(401);
		const key = await json(call("/auth/v1/keys", { app: "birthday", body: { name: "agent", userId: 1 } }));
		expect((await call("/cloud/api/v1/apps/jobs", { method: "PUT", body: { on: true }, headers: { Authorization: `Bearer ${key.key}` } })).status).toBeGreaterThanOrEqual(401);
		expect((await turn("nothing", true)).status).toBe(404);
	});

	it("says to everybody only whether an app fits", async () => {
		expect(Object.keys(await json(call("/info")))).toEqual(["server", "oldest"]);
		expect(await json(call("/birthday/info", { app: "birthday" }))).toMatchObject({ server: 7, ai: { text: expect.any(Boolean) }, files: { jobs: false, mail: false } });
	});

	it("keeps the session of one app out of another", async () => {
		await turn("pills", true);
		expect((await call("/pills/api/v1/sync", { app: "birthday" })).status).toBe(401);
	});

	it("answers for every app", async () => {
		for (const app of ["mail", "messenger", "jobs", "calendar", "pills", "dialer"]) await turn(app, true);
		for (const app of ["auth", "cloud", "push", "mail", "messenger", "jobs", "calendar", "birthday", "pills", "dialer"]) expect([app, (await call(`/${app}/health`)).status]).toEqual([app, 200]);
		for (const app of ["messenger", "jobs", "calendar", "birthday", "pills", "dialer"]) {
			const page = await call(`/${app}/`);
			expect([app, page.status, page.headers.get("Location")]).toEqual([app, expect.any(Number), page.status === 200 ? null : expect.stringMatching(new RegExp(`^/${app}/`))]);
		}
	});

	it("passes changes on between the apps", async () => {
		await turn("calendar", true);
		// Who never opened Calendar has nothing there to keep up to date.
		await call("/calendar/api/v1/calendars", { app: "calendar" });
		const person = { name: "Mina", starred: false, events: [{ kind: "birthday", calendar: "gregorian", month: 3, day: 4, year: 1990 }] };
		const added = await call("/birthday/api/v1/people", { app: "birthday", body: person });
		expect(added.status).toBeLessThan(300);
		// Birthday answers first and tells Calendar afterwards.
		await vi.waitFor(async () => {
			const { calendars } = await json(call("/calendar/api/v1/calendars", { app: "calendar" }));
			expect(calendars.map((c: { kind: string }) => c.kind)).toContain("birthdays");
		});
	});
});

describe("pages below a path", () => {
	it("lead back below it", async () => {
		const to = await call("/birthday/");
		const login = await call(to.headers.get("Location") ?? "/birthday/");
		const html = await login.text();
		expect(html).toContain('data-root="/birthday"');
		const links = [...html.matchAll(/ (?:href|src|action)="(\/[^"]*)"/g)].map((m) => m[1]);
		expect(links.length).toBeGreaterThan(3);
		expect(links.filter((l) => !l.startsWith("/birthday/"))).toEqual([]);
		for (const file of links.filter((l) => /\.(css|js|png)$/.test(l))) expect([file, (await call(file)).status]).toEqual([file, 200]);
	});

	it("keep one app's cookies from another", async () => {
		const form = new URLSearchParams({ username: "owner", password: PASSWORD });
		const res = await SELF.fetch(`${AT}/birthday/login`, { method: "POST", body: form, redirect: "manual", headers: { Origin: AT, "Sec-Fetch-Site": "same-origin" } });
		const cookies = res.headers.getSetCookie();
		expect(cookies.length).toBeGreaterThan(1);
		for (const c of cookies) expect(c).toContain("Path=/birthday");
		const signedIn = await call("/birthday/", { headers: { Cookie: cookies.map((c) => c.split(";")[0]).join("; ") } });
		expect(signedIn.status).toBe(200);
	});

	it("are as they were on a domain of the app's own", async () => {
		await turn("mail", true);
		const html = await (await call("https://mail.test/login")).text();
		expect(html).toContain('href="/coco.css"');
		expect(html).not.toContain("data-root");
		expect((await call("https://mail.test/login.js")).status).toBe(200);
		expect((await call("/mail/login.js")).status).toBe(200);
		expect(await (await call("/mail/login")).text()).toContain('href="/mail/coco.css"');
		expect((await call("/mail/login")).headers.get("Content-Security-Policy")).toContain("script-src 'self'");
	});

	it("tell other programs the whole address", async () => {
		await turn("jobs", true);
		const at = `${AT}/jobs`;
		for (const path of ["/.well-known/oauth-protected-resource/jobs/mcp", "/jobs/.well-known/oauth-protected-resource/mcp"]) expect(await json(call(path))).toMatchObject({ resource: `${at}/mcp`, authorization_servers: [at] });
		expect(await json(call("/.well-known/oauth-authorization-server/jobs"))).toMatchObject({ issuer: at, token_endpoint: `${at}/oauth/token` });
		expect((await call("/jobs/mcp", { body: {} })).headers.get("WWW-Authenticate")).toContain(`${at}/.well-known/`);
	});

	it("need the slash at the end", async () => {
		expect((await call("/mail")).headers.get("Location")).toBe(`${AT}/mail/`);
	});
});

describe("Coco Cloud", () => {
	const web = (path: string, cookie = "", form?: Record<string, string>) =>
		SELF.fetch(`${AT}/cloud${path}`, {
			method: form ? "POST" : "GET",
			redirect: "manual",
			headers: { Cookie: cookie, ...(form && { Origin: AT, "Sec-Fetch-Site": "same-origin" }) },
			...(form && { body: new URLSearchParams(form) }),
		});
	const enter = async () => (await web("/login", "", { username: "owner", password: PASSWORD })).headers.getSetCookie().map((c) => c.split(";")[0]).join("; ");

	it("is what the server's address leads to", async () => {
		expect((await call("/")).headers.get("Location")).toBe(`${AT}/cloud/`);
		expect((await web("/")).headers.get("Location")).toBe("/cloud/login");
		expect((await web("/apps/jobs", "", { on: "yes" })).status).toBe(401);
	});

	it("turns apps on and off", async () => {
		const cookie = await enter();
		await turn("jobs", false);
		expect((await web("/apps/jobs", cookie, { on: "yes" })).headers.get("Location")).toBe("/cloud/");
		expect((await json(call("/info", { app: "birthday" }))).apps.jobs.on).toBe(true);
		const page = await (await web("/", cookie)).text();
		expect(page).toContain(`href="${AT}/jobs/"`);
		for (const path of ["/ai", "/ai/text", "/ai/search", "/ai/live", "/server"]) expect([path, (await web(path, cookie)).status]).toEqual([path, 200]);
		expect((await web("/ai/nothing", cookie)).status).toBe(404);
	});

	it("isn't for the session of another app", async () => {
		expect((await call("/cloud/api/v1/ai", { app: "birthday" })).status).toBe(401);
	});

	it("chooses who does the AI, for every app", async () => {
		const set = (part: string, body: object) => call(`/cloud/api/v1/ai/${part}`, { method: "PUT", app: "cloud", body });
		const works = async () => (await json(call("/info", { app: "jobs" }))).ai;
		expect((await set("text", { who: "off" })).status).toBe(200);
		expect(await works()).toMatchObject({ text: false, voice: false });
		expect((await set("text", { who: "cloudflare" })).status).toBe(200);
		expect(await works()).toMatchObject({ text: true });
		expect((await set("search", { who: "exa" })).status).toBe(400);
		expect((await set("text", { who: "chatgpt" })).status).toBe(409);
		expect((await set("text", { who: "own", url: "http://10.0.0.1/v1", model: "m", key: "k" })).status).toBe(400);
		expect(await json(call("/cloud/api/v1/ai", { app: "cloud" }))).toMatchObject({ text: { who: "cloudflare", hasKey: false } });
	});

	it("gives what opens a live conversation to Coco Cloud alone", async () => {
		const access = `x.${btoa(JSON.stringify({ exp: 4_000_000_000 }))}.x`;
		const given = bound as unknown as { CHATGPT_LOGIN?: string };
		const ask = (app?: string) => call("/cloud/api/v1/ai/live/access", { app, body: {} });
		expect((await ask("cloud")).status).toBe(409);
		given.CHATGPT_LOGIN = JSON.stringify({ access, refresh: "renews-it", accountId: "acc" });
		try {
			expect(await aiWorks(bound, { waitUntil() {} })).toMatchObject({ live: true });
			expect(await liveAccess(bound, { waitUntil() {} })).toEqual({ access, account: "acc", until: 4_000_000_000_000 });
			await chooseAi(bound, { waitUntil() {} }, 1, "live", { who: "off" });
			await expect(liveAccess(bound, { waitUntil() {} })).rejects.toThrow("Live conversation is off");
			await expect(chooseAi(bound, { waitUntil() {} }, 1, "live", { who: "cloudflare" })).rejects.toThrow("Choose one of these");
			expect((await ask("jobs")).status).toBe(401);
			expect((await ask()).status).toBe(401);
		} finally {
			delete given.CHATGPT_LOGIN;
			await saveAi(bound, {});
		}
	});

	it("never shows a key, nor keeps it readable", async () => {
		await saveAi(bound, { AI_URL: "https://ai.example/v1", AI_MODEL: "m", AI_KEY: "very-secret" });
		expect(await bound.DB.prepare("SELECT value FROM coco_settings").first("value")).not.toContain("very-secret");
		expect(await aiChoices(bound)).toMatchObject({ text: { who: "own", url: "https://ai.example/v1", hasKey: true } });
		// Another address with the old key would send it there.
		await expect(chooseAi(bound, { waitUntil() {} }, 1, "search", { who: "exa" })).rejects.toThrow("key is missing");
		const refused = await web("/ai/text", await enter(), { who: "own", url: "http://ai.example", model: "m", "key-own": "typed-secret" });
		expect(refused.status).toBe(400);
		const html = await refused.text();
		expect(html).toContain("must begin with https://");
		expect(html).not.toMatch(/very-secret|typed-secret/);
		await saveAi(bound, {});
	});
});

describe("scheduled work", () => {
	it("is due by the clock, for the apps that are on", () => {
		const at = (time: string) => Date.parse(`2026-12-28T${time}Z`);
		expect(isDue("17 */6 * * *", new Date(at("12:17:00")))).toBe(true);
		expect(isDue("17 */6 * * *", new Date(at("13:17:00")))).toBe(false);
		expect(dueAt(at("12:01:00"), new Set(["calendar"]))).toEqual([]);
		expect(dueAt(at("12:05:00"), new Set(["calendar", "jobs"])).map(([part]) => part)).toEqual(["jobs", "calendar"]);
		expect(dueAt(at("03:17:00"), new Set()).map(([part]) => part)).toEqual(["auth"]);
	});

	it("runs to its end in an object of its own", async () => {
		await bound.DB.prepare("INSERT INTO auth_attempts (scope, key, ts) VALUES ('ip', 'old', 1)").run();
		const runner = bound.RUNNER.getByName("auth");
		await runner.run("auth", "17 3 * * *", Date.now());
		expect(await bound.DB.prepare("SELECT COUNT(*) AS n FROM auth_attempts WHERE key = 'old'").first("n")).toBe(0);
		for (const [part, cron] of [["jobs", "* * * * *"], ["mail", "*/2 * * * *"], ["mail", "17 */6 * * *"], ["calendar", "*/5 * * * *"]] as const) await runner.run(part, cron, Date.now());
	});
});
