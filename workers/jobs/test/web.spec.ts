import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { agent, application, BASE, call, entry, given, job, lastActivity, material, ok, phone, posting, signIn, unique, uuid, workFor } from "./helpers";
import { PHOTO } from "./jpeg";

const FORM = { origin: BASE, "content-type": "application/x-www-form-urlencoded" };
const send = (path: string, body: string | URLSearchParams, headers: Record<string, string> = {}) => SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { ...FORM, ...headers }, body: body.toString(), redirect: "manual" });

const sessionIn = (res: Response) => res.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
async function login(username = "owner"): Promise<string> {
	const res = await send("/login", `username=${username}&password=password`);
	expect(res.status).toBe(303);
	return sessionIn(res);
}
const page = (cookie: string, path: string) => SELF.fetch(`${BASE}${path}`, { headers: { cookie }, redirect: "manual" });
const html = async (cookie: string, path: string) => {
	const res = await page(cookie, path);
	expect(res.status, path).toBe(200);
	return res.text();
};
const post = (cookie: string, path: string, form: Record<string, string> | [string, string][]) => send(path, new URLSearchParams(form), { cookie });

/** Follows a form that was accepted, as the browser does: with the note about what was done. */
async function follow(cookie: string, res: Response): Promise<string> {
	expect(res.status, await res.clone().text()).toBe(303);
	const note = res.headers.getSetCookie().find((c) => c.startsWith("note="))!.split(";")[0];
	return html(`${cookie}; ${note}`, res.headers.get("location")!);
}
/** Presses the Undo (or Redo) of the note on a page. */
const pressUndo = async (cookie: string, text: string) => follow(cookie, await post(cookie, "/undo", { ids: /name="ids" value="([\d,]+)"/.exec(text)![1], back: "/jobs" }));

describe("signing in to the web app", () => {
	it("sends signed-out visitors to the login page, and rejects a wrong password", async () => {
		for (const path of ["/", "/jobs", "/control/agents", "/nowhere"]) {
			const r = await page("", path);
			expect(r.status).toBe(302);
			expect(r.headers.get("location")).toBe("/login");
		}
		const bad = await send("/login", "username=owner&password=nope");
		expect(bad.status).toBe(401);
		expect(await bad.text()).toContain("Wrong username or password");
	});

	it("asks for the code of an account with two-step verification", async () => {
		const first = await send("/login", "username=careful&password=password");
		expect(first.headers.getSetCookie().some((c) => c.startsWith("coco_at="))).toBe(false);
		const mfaToken = /name="mfaToken" value="([^"]+)"/.exec(await first.text())![1];
		const wrong = await send("/login/mfa", new URLSearchParams({ mfaToken, code: "000000" }));
		expect(wrong.status).toBe(401);
		expect(await wrong.text()).toContain(`value="${mfaToken}"`);
		const right = await send("/login/mfa", new URLSearchParams({ mfaToken, code: "123456" }));
		expect(right.status).toBe(303);
		expect(await html(sessionIn(right), "/")).toContain("<h1>Today</h1>");
	});

	it("is only for the owner, who can log out", async () => {
		const member = await login("alice");
		const refused = await page(member, "/jobs");
		expect(refused.status).toBe(403);
		expect(await refused.text()).toContain("only for its owner");
		expect((await post(member, "/jobs/new", { posting: "x" })).status).toBe(403);
		expect((await send("/login", "username=mallory&password=password")).status).toBe(403);
		const { key } = await agent();
		expect((await page(`coco_at=${key}`, "/jobs")).status).toBe(403);

		const cookie = await login();
		const out = await post(cookie, "/logout", {});
		expect(out.headers.get("location")).toBe("/login");
		expect(out.headers.getSetCookie().find((c) => c.startsWith("coco_at="))).toMatch(/^coco_at=;.*Max-Age=0/);
	});

	it("shows what was written when the session is over, and refuses forms of other sites", async () => {
		const text = "A long answer that took an hour to write";
		const lost = await send("/profile/material", new URLSearchParams({ text }));
		expect(lost.status).toBe(401);
		expect(await lost.text()).toContain(text);
		const cookie = await login();
		expect((await send("/jobs/new", new URLSearchParams({ posting: "x" }), { cookie, origin: "https://evil.example" })).status).toBe(403);
	});
});

describe("web pages", () => {
	it("have a strict policy, are never cached, and answer 404 for what isn't there", async () => {
		const cookie = await login();
		const r = await page(cookie, "/");
		const policy = r.headers.get("content-security-policy")!;
		expect(policy).toContain("default-src 'none'");
		expect(policy).toContain("script-src 'self'");
		expect(policy).not.toContain("unsafe");
		expect(r.headers.get("cache-control")).toContain("no-store");
		// "no-referrer" makes browsers send forms with `Origin: null`, which is refused.
		expect(r.headers.get("referrer-policy")).toBe("same-origin");
		expect(await r.text()).toMatch(/^<!DOCTYPE html><html lang="en">/);
		for (const path of ["/nowhere", `/jobs/${uuid()}`, `/profile/entries/${uuid()}`]) expect((await page(cookie, path)).status, path).toBe(404);
		expect((await SELF.fetch(`${BASE}/api/nowhere`)).headers.get("content-type")).toContain("json");
	});

	it("get their look from the worker itself, signed in or not", async () => {
		const page = await (await SELF.fetch(`${BASE}/login`)).text();
		for (const [, address] of page.matchAll(/(?:href|src)="(\/ui\/[^"]+)"/g)) {
			const res = await SELF.fetch(`${BASE}${address}`);
			expect(res.status, address).toBe(200);
			expect(res.headers.get("cache-control")).toContain("immutable");
			await res.arrayBuffer();
		}
		expect(page).toContain("/coco.css");
	});

	it("all open", async () => {
		const cookie = await login();
		const a = await application(2);
		const pages = ["/", "/chat", "/jobs", "/jobs?filter=collected", "/jobs?filter=skipped", "/jobs?filter=closed", "/jobs?q=engineer", "/jobs/new", `/jobs/${a.job.id}`, `/jobs/${a.job.id}/edit`, `/jobs/${a.job.id}/status`, "/profile", "/profile/basics", "/profile/intros/new", `/profile/entries/${a.entry.id}`, `/profile/entries/${a.entry.id}/edit`, `/profile/material/${a.material.id}`, `/profile/bullets/${a.bullet.id}`, "/control", "/control/search", "/control/search/new", "/control/search/lists", "/control/agents", "/control/agents/new", "/control/guide", "/control/settings"];
		for (const type of ["job", "volunteer", "project", "education", "writing"]) pages.push(`/profile/entries/new?type=${type}`);
		for (const filter of ["all", "runs", "found", "skipped", "emails", "errors"]) pages.push(`/control/activity?filter=${filter}`);
		for (const path of pages) await html(cookie, path);
	});

	it("show hostile text as text and link only to web addresses", async () => {
		const cookie = await login();
		const evil = `<script>alert(1)</script>"><img src=x onerror=alert(2)>`;
		const j = await job({ title: `Engineer ${evil}`, location: evil, posting: `</textarea>${evil}` });
		await ok(signIn(), "POST", `/jobs/${j.id}/notes`, { text: `javascript:alert(3) ${evil}` });
		for (const path of ["/jobs?filter=collected", `/jobs/${j.id}`, `/jobs/${j.id}/edit`, "/control/activity"]) {
			const text = await html(cookie, path);
			expect(text, path).toContain("&lt;script&gt;alert(1)");
			expect(text, path).not.toContain("<script>alert");
			expect(text, path).not.toContain("<img src=x");
			expect(text, path).not.toContain(`href="javascript:`);
		}
		for (const [link] of (await html(cookie, `/jobs/${j.id}`)).matchAll(/<a [^>]*href="https?:[^>]*>/g)) expect(link).toContain(`rel="noopener noreferrer"`);
	});
});

describe("jobs on the web", () => {
	it("adds a job once, keeps what was typed when it is refused, and changes its facts", async () => {
		const cookie = await login();
		const form = { id: uuid(), title: `Engineer ${unique()}`, posting: "First line\r\nSecond line" };
		const refused = await post(cookie, "/jobs/new", { ...form, url: "javascript:alert(1)" });
		expect(refused.status).toBe(400);
		const again = await refused.text();
		expect(again).toContain(`value="${form.title}"`);
		expect(again).toContain("Second line");
		expect(again).toContain('role="alert"');

		const res = await post(cookie, "/jobs/new", form);
		expect(await follow(cookie, res)).toContain("Added. An agent judges it next.");
		const path = res.headers.get("location")!;
		// Sent twice, by a second press or a retry: still one job.
		expect((await post(cookie, "/jobs/new", form)).headers.get("location")).toBe(path);
		const get = () => ok(signIn(), "GET", path);
		expect((await get()).posting).toBe("First line\nSecond line");

		const { title, company, location } = posting();
		await follow(cookie, await post(cookie, `${path}/edit`, { title, company, location, postedOn: "2026-12-01", url: "example.org/job", posting: "New" }));
		expect(await get()).toMatchObject({ company, postedOn: "2026-12-01", url: "https://example.org/job", posting: "New" });
	});

	it("changes several jobs, says which weren't right for it, and undoes all of it", async () => {
		const cookie = await login();
		const [a, b, sent] = [await job(), await job(), await job()];
		await ok(signIn(), "POST", "/jobs/status", { ids: [sent.id], status: "submitted" });
		const status = (id: string) => ok(signIn(), "GET", `/jobs/${id}`);
		const ids = [a, b, sent].map((j): [string, string] => ["ids", j.id]);

		const text = await follow(cookie, await post(cookie, "/jobs/change", [...ids, ["to", "skipped"], ["skipReason", "Too far"], ["back", "/jobs"]]));
		expect(text).toContain("Skipped: 2 jobs. 1 not changed: only jobs that weren&#39;t sent can be skipped");
		expect(await status(a.id)).toMatchObject({ status: "skipped", statusReason: "Too far" });
		expect((await status(sent.id)).status).toBe("submitted");
		expect(await pressUndo(cookie, text)).toContain("Undone");
		for (const j of [a, b]) expect((await status(j.id)).status).toBe("found");

		await follow(cookie, await post(cookie, "/jobs/change", [["ids", sent.id], ["to", "chosen"], ["status", "interview"], ["reason", ""]]));
		expect((await status(sent.id)).status).toBe("interview");
		expect(await follow(cookie, await post(cookie, "/jobs/change", { to: "skipped" }))).toContain("No job is selected");
		expect((await post(cookie, "/jobs/change", { to: "skipped", back: "https://evil.example/" })).headers.get("location")).toBe("/");
	});

	it("sets the status of one job on a page of its own, and comes back to the job with its list", async () => {
		const cookie = await login();
		const j = await job();
		const chosen = /<input[^>]*value="found"[^>]*>/.exec(await html(cookie, `/jobs/${j.id}/status`))![0];
		expect(chosen).toContain("checked");
		await follow(cookie, await post(cookie, `/jobs/${j.id}/status`, { status: "interview", reason: "On Monday" }));
		expect(await ok(signIn(), "GET", `/jobs/${j.id}`)).toMatchObject({ status: "interview", statusReason: "On Monday" });
		const back = `/jobs/${j.id}?filter=submitted&q=x`;
		expect((await post(cookie, `/jobs/${j.id}/status`, { status: "offer", back })).headers.get("location")).toBe(back);
		expect((await post(cookie, `/jobs/${j.id}/status`, { status: "offer", back: "/control" })).headers.get("location")).toBe(`/jobs/${j.id}`);
	});

	it("ticks all of the page without scripts", async () => {
		const cookie = await login();
		const j = await job();
		const box = new RegExp(`<input type="checkbox" name="ids" value="${j.id}"[^>]*>`);
		expect(box.exec(await html(cookie, "/jobs?filter=collected"))![0]).not.toContain("checked");
		expect(box.exec(await html(cookie, "/jobs?filter=collected&all=1"))![0]).toContain("checked");
	});

	it("takes the photo for CVs, shows it and takes it away", async () => {
		const cookie = await login();
		const body = new FormData();
		body.append("file", new File([PHOTO], "me.jpg", { type: "image/jpeg" }));
		const res = await SELF.fetch(`${BASE}/profile/photo`, { method: "POST", headers: { cookie, origin: BASE }, body, redirect: "manual" });
		const shown = await follow(cookie, res);
		const file = await page(cookie, /src="(\/profile\/photo[^"]*)"/.exec(shown)![1]);
		expect(file.headers.get("content-type")).toBe("image/jpeg");
		expect(new Uint8Array(await file.arrayBuffer())).toEqual(PHOTO);
		expect((await page("", "/profile/photo")).status).toBe(302);
		expect(await follow(cookie, await post(cookie, "/profile/photo/delete", {}))).not.toContain("Take it away");
	});

	it("keeps notes", async () => {
		const cookie = await login();
		const j = await job();
		const text = `Note ${unique()}`;
		expect(await follow(cookie, await post(cookie, `/jobs/${j.id}/notes`, { id: uuid(), text }))).toContain(text);
		const note = (await ok(signIn(), "GET", `/jobs/${j.id}`)).notes[0];
		await follow(cookie, await post(cookie, `/jobs/${j.id}/notes/${note.id}`, { text: "Changed" }));
		await follow(cookie, await post(cookie, `/jobs/${j.id}/notes/${note.id}/delete`, {}));
		expect((await ok(signIn(), "GET", `/jobs/${j.id}`)).notes).toEqual([]);
	});
});

describe("Today on the web", () => {
	it("says what Coco is doing, once it is turned on", async () => {
		const cookie = await login();
		expect(await html(cookie, "/")).not.toContain("Everything is done");
		expect(await follow(cookie, await post(cookie, "/control/coco/on", {}))).toContain("Turn it off");
		await env.DB.prepare("UPDATE jobs_work SET status = 'cancelled'").run();
		expect(await html(cookie, "/")).toContain("Everything is done");
		await env.DB.prepare("UPDATE jobs_settings SET rests_until = ?, rests_why = 'ai_used_up'").bind(Date.now() + 60_000).run();
		await job();
		const text = await html(cookie, "/");
		expect(text).toContain("Your AI has reached its limit for now");
		expect(text).toContain("1 more thing to do after that");
		expect(await follow(cookie, await post(cookie, "/control/coco/off", {}))).toContain("Turn it on");
	});

	it("opens a task on a page that tells who they are, and leads on to the next", async () => {
		const cookie = await login();
		const a = await application();
		await a.complete({ cv: a.cv(), questions: [{ question: "How many users?", why: "Scale" }, { question: "How many people?", why: "Lead" }] });
		const ids = [...(await html(cookie, "/")).matchAll(/href="\/today\/([^"?]+)"/g)].map((m) => m[1]);
		const { items } = await a.get();
		const at = ids.findIndex((id) => items.some((i: { id: string }) => i.id === id));
		const text = await html(cookie, `/today/${ids[at]}`);
		expect(text).toContain(`${at + 1} of ${ids.length}`);
		expect(text).toMatch(/What they make[^]*Maps[^]*Your answer/);
		expect(text).toContain(`/today/${ids[at + 1]}`);
		const done = await post(cookie, `/today/${ids[at]}/dismiss`, { back: `/today/${ids[at]}?next=${ids[at + 1]}` });
		const note = done.headers.getSetCookie().find((c) => c.startsWith("note="))!.split(";")[0];
		const on = await page(`${cookie}; ${note}`, done.headers.get("location")!);
		expect(on.headers.get("location")).toBe(`/today/${ids[at + 1]}`);
		const said = await html(`${cookie}; ${note}`, on.headers.get("location")!);
		expect(said).toContain("Marked as not needed");
		expect(said).toContain(`${at + 1} of ${ids.length - 1}`);
		expect((await page(cookie, `/today/${uuid()}`)).headers.get("location")).toBe("/");
	});

	it("shows the draft of a message, then the owner's words and where to send them", async () => {
		const cookie = await login();
		const a = await application(1);
		await a.complete({ cv: a.cv() });
		await ok(signIn(), "POST", `/jobs/${a.job.id}/submitted`, {});
		const at = `/jobs/${a.job.id}`;
		const { id } = await a.item("message");
		expect(await html(cookie, at)).toContain("A message is drafted for you next");
		const { id: work } = await workFor("message", a.job.id);
		const { claim } = await given(a.key, work);
		expect((await call(a.key, "POST", `/work/${work}/complete`, { claim, messages: [{ id, text: "Hi, how do you test?", sources: [], reach: "a@example.com" }] })).status).toBe(200);
		expect(await html(cookie, at)).toMatch(/mailto:a@example\.com[^]*The draft[^]*how do you test\?[^]*In your words/);
		const said = await follow(cookie, await post(cookie, `/today/${id}/write`, { text: "Hello from me", back: at }));
		expect(said).toMatch(/Now send it to them[^]*Your message[^]*Hello from me[^]*13 characters[^]*I wrote to them/);
		expect(said).not.toContain("The draft");
	});

	it("takes an application from the draft to the PDF and the submission", async () => {
		await ok(signIn(), "PUT", "/profile/basics", { name: "Robin Example" });
		const cookie = await login();
		const a = await application();
		await a.complete({ cv: a.cv("one"), drafts: [a.draft("one")], answers: [], questions: [] });
		const { id } = await a.item("rewrite");
		const card = await html(cookie, `/jobs/${a.job.id}`);
		expect(card).toContain("Draft one");

		// The draft itself is refused, and the page it was on shows the item open with the text in it.
		const same = await post(cookie, `/today/${id}/rewrite`, { text: "Draft one", back: `/jobs/${a.job.id}` });
		expect(same.status).toBe(400);
		expect(await same.text()).toMatch(new RegExp(`<details[^>]*open[^>]*id="item-${id}"`));

		const mine = `In my words ${unique()}`;
		const text = await follow(cookie, await post(cookie, `/today/${id}/rewrite`, { text: mine, back: `/jobs/${a.job.id}` }));
		expect(text).toContain(mine);
		expect((await a.get()).status).toBe("ready");
		const resume = await html(cookie, `/jobs/${a.job.id}/resume`);
		expect(resume).toContain(mine);
		expect(resume).toContain(`href="/jobs/${a.job.id}/cv.pdf"`);
		expect(resume).toContain("The resume for this job");
		expect(await html(cookie, `/jobs/${a.job.id}`)).not.toContain("The resume for this job");
		const pdf = await page(cookie, `/jobs/${a.job.id}/cv.pdf`);
		expect(resume).toContain(`href="/jobs/${a.job.id}/cv.pdf?save"`);
		expect((await page(cookie, `/jobs/${a.job.id}/cv.pdf?save`)).headers.get("content-disposition")).toMatch(/^attachment; .*\.pdf/);
		expect(pdf.headers.get("content-type")).toBe("application/pdf");
		await follow(cookie, await post(cookie, `/jobs/${a.job.id}/submitted`, { back: "/" }));
		expect((await a.get()).status).toBe("submitted");
	});

	it("saves an answer as material", async () => {
		const cookie = await login();
		const a = await application();
		await a.complete({ cv: a.cv(), drafts: [], answers: [], questions: [{ question: "How many people?", why: "The form asks", entryId: a.entry.id }] });
		const { id } = await a.item("answer");
		const text = `Five of us ${unique()}`;
		await follow(cookie, await post(cookie, `/today/${id}/answer`, { text, back: "/" }));
		const saved = (await ok(signIn(), "GET", `/profile/entries/${a.entry.id}`)).material.find((m: { text: string }) => m.text.includes(text));
		expect(saved.addedBy).toBe("owner");
	});
});

describe("the profile on the web", () => {
	it("adds, changes and deletes an entry with what belongs to it", async () => {
		const cookie = await login();
		const form = { id: uuid(), type: "education", onCv: "yes", degree: "M.Sc.", school: "Example School", start: "soon" };
		const refused = await post(cookie, "/profile/entries/new", form);
		expect(refused.status).toBe(400);
		const text = await refused.text();
		expect(text).toContain("Start must");
		expect(text).toContain('value="M.Sc."');
		const res = await post(cookie, "/profile/entries/new", { ...form, start: "2020" });
		await follow(cookie, res);
		const path = res.headers.get("location")!;

		const words = `What happened ${unique()}`;
		expect(await follow(cookie, await post(cookie, `${path}/material`, { id: uuid(), text: words }))).toContain(words);
		const deleted = await follow(cookie, await post(cookie, `${path}/delete`, {}));
		expect((await page(cookie, path)).status).toBe(404);
		await pressUndo(cookie, deleted);
		expect(await html(cookie, path)).toContain(words);
	});

	it("puts a resume together: its words, skills, entries and their order", async () => {
		const cookie = await login();
		const owner = signIn();
		const group = uuid();
		await follow(cookie, await post(cookie, "/profile/skills/new", { id: group, name: "Tools", skills: "Git\nNext.js | nextdotjs\n\n" }));
		const skills = async () => (await ok(owner, "GET", "/profile")).basics.skillGroups.find((g: { id: string }) => g.id === group).items;
		const [git, next] = await skills();
		expect(next).toMatchObject({ name: "Next.js", icon: "nextdotjs" });
		// Another order and a new name: they are still the same skills.
		await follow(cookie, await post(cookie, `/profile/skills/${group}`, { name: "Tools", skills: "next.js\nGit 3" }));
		expect(await skills()).toEqual([{ id: next.id, name: "next.js" }, { id: git.id, name: "Git 3" }]);

		const [a, b] = [await entry(), await entry()];
		const [one, two] = [await ok(owner, "POST", "/profile/bullets", { entryId: a.id, text: "First **line**{hl}" }), await ok(owner, "POST", "/profile/bullets", { entryId: a.id, text: "Second line" })];
		const id = uuid();
		const path = `/profile/resumes/${id}`;
		expect(await follow(cookie, await post(cookie, "/profile/resumes/new", { id, name: "Backend", headline: "Backend Developer", introId: "", path: `/${unique()}` }))).toContain("Backend Developer");
		const resume = async () => (await ok(owner, "GET", "/resumes")).resumes.find((r: { id: string }) => r.id === id);
		expect((await resume()).sections).not.toContain("languages");
		await follow(cookie, await post(cookie, `${path}/entries/${a.id}`, { on: "yes", title: "", bullets: one.id }));
		await follow(cookie, await post(cookie, `${path}/entries/${a.id}`, [["on", "yes"], ["title", "Lead"], ["bullets", one.id], ["bullets", two.id]]));
		await follow(cookie, await post(cookie, `${path}/entries/${a.id}/up`, { what: two.id }));
		await follow(cookie, await post(cookie, `${path}/entries/${b.id}`, { on: "yes", title: "" }));
		await follow(cookie, await post(cookie, `${path}/up`, { what: b.id }));
		await follow(cookie, await post(cookie, `${path}/skills`, { items: git.id, [`name-${group}`]: "OS & Tools" }));
		const shown = await follow(cookie, await post(cookie, `${path}/up`, { what: "skills" }));
		expect(shown).toContain('First <mark class="hl">line</mark>');
		expect(shown).toContain("OS &amp; Tools");
		const now = await resume();
		expect(now.entries).toEqual([{ id: b.id, bullets: [] }, { id: a.id, title: "Lead", bullets: [two.id, one.id] }]);
		expect(now.skillGroups).toEqual([{ id: group, name: "OS & Tools", items: [git.id] }]);
		expect(now.sections.indexOf("skills")).toBeLessThan(now.sections.indexOf("experience"));
		for (const part of ["/edit", "/skills", `/entries/${a.id}`]) expect(await html(cookie, path + part)).toContain("Backend");
		expect((await page(cookie, `${path}/cv.pdf`)).status).toBeLessThan(410);
		await follow(cookie, await post(cookie, `${path}/entries/${b.id}`, { title: "" }));
		expect((await resume()).entries).toHaveLength(1);
	});

	it("keeps a document and gives it back only as a download", async () => {
		const cookie = await login();
		const e = await entry();
		const body = new FormData();
		body.set("id", uuid());
		body.set("file", new File(["<script>alert(1)</script>"], "Zeugnis ü.html", { type: "text/html" }));
		const res = await SELF.fetch(`${BASE}/profile/entries/${e.id}/documents`, { method: "POST", headers: { cookie, origin: BASE }, body, redirect: "manual" });
		const text = await follow(cookie, res);
		const file = await page(cookie, /href="(\/profile\/documents\/[^"]+)"/.exec(text)![1]);
		expect(file.headers.get("content-disposition")).toMatch(/^attachment/);
		expect(file.headers.get("x-content-type-options")).toBe("nosniff");
		expect(await file.text()).toBe("<script>alert(1)</script>");
	});

	it("saves the basics with their links", async () => {
		const cookie = await login();
		await follow(cookie, await post(cookie, "/profile/basics", [["name", "Robin Example"], ["email", "robin@example.com"], ["linkLabel", "Site"], ["linkUrl", "robin.example.com"], ["linkLabel", "Gone"], ["linkUrl", ""]]));
		expect((await ok(signIn(), "GET", "/profile")).basics).toMatchObject({ name: "Robin Example", links: [{ label: "Site", url: "https://robin.example.com" }] });
	});
});

describe("Control on the web", () => {
	it("shows the key of a new agent once, and revokes it", async () => {
		const cookie = await login();
		const name = `Scout ${unique()}`;
		const made = await post(cookie, "/control/agents/new", [["id", uuid()], ["name", name], ["rights", "search"], ["rights", "work"]]);
		expect(made.status).toBe(200);
		const answer = await made.text();
		const key = /test-key-[\d.]*\d/.exec(answer)![0];
		expect(answer).toContain(`- Your key: ${key}`);
		expect(answer).toContain(`# Coco Jobs: guide for ${name}`);
		expect((await SELF.fetch(`${BASE}/api/guide`, { headers: { authorization: `Bearer ${key}` } })).status).toBe(200);
		const list = await html(cookie, "/control/agents");
		expect(list).toContain(name);
		expect(list).not.toContain(key);
		const { agents } = await ok(signIn(), "GET", "/agents");
		const { id } = agents.find((a: { name: string }) => a.name === name);
		await follow(cookie, await post(cookie, `/control/agents/${id}/revoke`, {}));
		expect((await SELF.fetch(`${BASE}/api/guide`, { headers: { authorization: `Bearer ${key}` } })).status).toBe(401);
	});

	it("shows what changed in Activity, and undoes and redoes it", async () => {
		const cookie = await login();
		const m = await material(null, "The old words");
		await follow(cookie, await post(cookie, `/profile/material/${m.id}`, { text: "The new words", entryId: "" }));
		const { id } = await lastActivity();
		const activity = await html(cookie, "/control/activity");
		expect(activity).toContain("The old words");
		expect(activity).toContain("The new words");
		const words = async () => (await ok(signIn(), "GET", "/profile")).general.find((x: { id: string }) => x.id === m.id).text;
		const undone = await follow(cookie, await post(cookie, "/undo", { ids: String(id), back: "/control/activity" }));
		expect(await words()).toBe("The old words");
		expect(undone).toContain("Redo");
		await pressUndo(cookie, undone);
		expect(await words()).toBe("The new words");
	});

	it("saves a search, the lists and the settings", async () => {
		const cookie = await login();
		const id = uuid();
		await follow(cookie, await post(cookie, "/control/search/new", { id, kinds: "IT", kindsMore: "Maps, ", workplace: "remote", countriesMore: "", amount: "48.108,60", currency: "EUR", per: "year", languages: "English", languagesMore: "", sponsor: "yes", note: "" }));
		const saved = async () => (await ok(signIn(), "GET", "/search")).searches.find((s: { id: string }) => s.id === id);
		expect(await saved()).toMatchObject({ kinds: ["IT", "Maps"], workplace: "remote", countries: [], pay: { amount: 48108.6, currency: "EUR", per: "year" }, languages: ["English"], sponsor: true, enabled: true });
		expect(await html(cookie, `/control/search/${id}`)).toContain("Remote IT or Maps jobs anywhere in the world");
		await follow(cookie, await post(cookie, `/control/search/${id}/off`, {}));
		expect((await saved()).enabled).toBe(false);
		await follow(cookie, await post(cookie, `/control/search/${id}/delete`, {}));
		expect(await saved()).toBeUndefined();
		await follow(cookie, await post(cookie, "/control/search/lists", { sources: "", companies: "Kartenwerk\r\n\r\n Gleisblick ", avoid: "" }));
		expect((await ok(signIn(), "GET", "/search")).companies).toEqual(["Kartenwerk", "Gleisblick"]);
		await follow(cookie, await post(cookie, "/control/settings", { websiteUrl: "robin.example.com", guideText: "Write in English." }));
		expect(await html(cookie, "/control/guide")).toContain("Write in English.");
	});

	it("lists the phones with how each is notified, in words, and removes one", async () => {
		const cookie = await login();
		const p = await phone("socket");
		const settings = await html(cookie, "/control/settings");
		expect(settings).toContain("Test phone");
		expect(settings).toContain("Always connected");
		expect(settings).toContain(`href="${env.AUTH_CONSOLE_URL}"`);
		// Nothing holds the connection of this phone, so the test waits for it.
		expect(await follow(cookie, await post(cookie, "/control/test-push", {}))).toContain("One that is away gets it when it is back");
		expect(await follow(cookie, await post(cookie, `/control/devices/${p.deviceId}/remove`, {}))).toContain("No phone is signed in");
	});

});
