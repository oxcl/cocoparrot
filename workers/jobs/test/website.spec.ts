import { env } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AppEnv } from "../src/lib";
import { tellWebsite } from "../src/website";
import { agent, application, call, entry, material, ok, signIn, unique, uuid } from "./helpers";

const t = signIn();
const URL_ = "https://site.example/hook";
const e = env as unknown as AppEnv;

let answer: () => Response;
let sent: { url: string; init: RequestInit }[];
beforeEach(() => {
	sent = [];
	answer = () => new Response(null, { status: 204 });
	vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
		sent.push({ url, init });
		return answer();
	});
});
afterEach(async () => {
	await ok(t, "PUT", "/website-hook", { url: "" });
	vi.unstubAllGlobals();
});
const setUp = () => ok(t, "PUT", "/website-hook", { url: URL_ });
const general = async () => (await ok(t, "GET", "/resumes")).resumes[0];
/** Puts these entries, and nothing else, on the general resume. */
const show = async (entries: object[], over: object = {}) => ok(t, "PUT", `/resumes/${(await general()).id}`, { entries, ...over });
const last = () => JSON.parse(sent.at(-1)!.init.body as string);

async function signature(secret: string, words: string): Promise<string> {
	const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
	return [...new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(words)))].map((b) => b.toString(16).padStart(2, "0")).join("");
}

describe("the owner's website", () => {
	it("is told its pages, signed, and again only when they change", async () => {
		await show([{ id: (await entry()).id }]);
		await tellWebsite(e);
		expect(sent).toHaveLength(0);
		const { secret } = await setUp();
		await tellWebsite(e);
		await tellWebsite(e);
		expect(sent).toHaveLength(1);
		const { url, init } = sent[0];
		const headers = init.headers as Record<string, string>;
		expect([url, init.redirect]).toEqual([URL_, "manual"]);
		expect(headers["X-Coco-Signature"]).toBe(`sha256=${await signature(secret, `${headers["X-Coco-Timestamp"]}.${init.body}`)}`);
		expect((await ok(t, "GET", "/website-hook")).sentAt).toBeGreaterThan(0);

		// What is on no page isn't its business.
		const added = await entry();
		await tellWebsite(e);
		expect(sent).toHaveLength(1);
		await show([{ id: added.id }]);
		await tellWebsite(e);
		expect(sent).toHaveLength(2);
		expect(last().profile.pages[0].entries.map((x: any) => x.id)).toEqual([added.id]);
	});

	it("is never told what is the owner's alone", async () => {
		const secret = `private-${unique()}`;
		await ok(t, "PUT", "/profile/basics", { name: "Robin Example", email: "robin@example.com", phone: `+49 ${secret}`, visa: secret, earliestStart: secret });
		const shown = await entry({ data: { organization: "Shown", title: "Engineer", reference: secret } });
		const hidden = await entry({ onCv: false, data: { organization: secret, title: "Engineer" } });
		await material(shown.id, secret);
		const { key } = await agent(["manage"]);
		const { run } = await ok(key, "POST", "/runs", { key: unique(), purpose: "x" });
		const source = await material(shown.id);
		await ok(key, "POST", "/profile/bullets", { entryId: shown.id, text: `Draft ${secret}`, sources: [source.id], runId: run.id });
		const mine = await ok(t, "POST", "/profile/bullets", { entryId: shown.id, text: "My **own words**{ul}", skills: ["Maps"] });
		await ok(t, "POST", "/profile/bullets", { entryId: shown.id, text: `Not chosen ${secret}` });
		await ok(t, "PUT", "/profile/basics", { intros: [{ id: uuid(), label: "x", text: secret }], skillGroups: [{ name: secret, items: [{ name: secret }] }] });
		await show([{ id: shown.id, bullets: [mine.id] }]);
		await ok(t, "PUT", `/profile/entries/${hidden.id}`, { onCv: true });
		await show([{ id: shown.id, bullets: [mine.id] }, { id: hidden.id }]);
		await ok(t, "PUT", `/profile/entries/${hidden.id}`, { onCv: false });
		await setUp();
		await tellWebsite(e);
		const { event, version, profile } = last();
		expect([event, version]).toEqual(["profile", 3]);
		expect(Object.keys(profile).sort()).toEqual(["languages", "links", "location", "name", "pages"]);
		expect(sent[0].init.body).not.toContain(secret);
		expect(profile.pages[0].entries).toEqual([{ id: shown.id, type: "job", data: { organization: "Shown", title: "Engineer", end: null }, bullets: [{ id: mine.id, text: "My **own words**{ul}", skills: ["Maps"] }] }]);
	});

	it("has a page for every resume with a path, each with its own choice and words", async () => {
		const [intro, group, kotlin, git] = [uuid(), uuid(), uuid(), uuid()];
		await ok(t, "PUT", "/profile/basics", { intros: [{ id: intro, label: "Backend", text: "I like **servers**." }], skillGroups: [{ id: group, name: "Languages", items: [{ id: kotlin, name: "Kotlin", icon: "kotlin" }, { id: git, name: "Git" }] }] });
		const app = await entry({ type: "project", data: { title: "App", users: "Nobody's business", tags: ["Kotlin"], logo: "https://example.com/a.png" } });
		const study = await entry({ type: "education", data: { degree: "BSc", coursework: ["Databases", "Networks"] } });
		await show([{ id: app.id }], { headline: "Software Engineer", introId: null, skillGroups: [] });
		const path = `/${unique()}`;
		const page = await ok(t, "POST", "/resumes", { name: "Backend", path, headline: "Backend Developer", introId: intro, sections: ["intro", "education", "projects", "skills"], entries: [{ id: app.id, title: "The app" }, { id: study.id, coursework: ["Networks"] }], skillGroups: [{ id: group, name: "Tools", items: [git] }] });
		await ok(t, "POST", "/resumes", { name: "Not on it", entries: [{ id: app.id }] });
		await setUp();
		await tellWebsite(e);
		const { pages } = last().profile;
		expect(pages.map((p: any) => [p.path, p.headline])).toEqual([["/", "Software Engineer"], [path, "Backend Developer"]]);
		expect(pages[0]).toMatchObject({ listed: true, email: "robin@example.com" });
		expect(pages[0].alias).toBeUndefined();
		expect(pages[1]).toEqual({
			path,
			alias: `/${page.alias}`,
			listed: true,
			email: "robin@example.com",
			headline: "Backend Developer",
			intro: "I like **servers**.",
			sections: ["intro", "education", "projects", "skills"],
			entries: [
				{ id: app.id, type: "project", data: { title: "The app", tags: ["Kotlin"], logo: "https://example.com/a.png" }, bullets: [] },
				{ id: study.id, type: "education", data: { degree: "BSc", coursework: ["Networks"], end: null }, bullets: [] },
			],
			skills: [{ id: group, group: "Tools", items: [{ id: git, name: "Git" }] }],
		});
		await ok(t, "DELETE", `/resumes/${page.id}`);
	});

	it("shows every project on the page of an application, the picked ones first", async () => {
		const a = await application();
		const [picked, other, onGeneral, hidden] = [await entry({ type: "project", data: { title: "Picked" } }), await entry({ type: "project", data: { title: "Other" } }), await entry({ type: "project", data: { title: "On general" } }), await entry({ type: "project", onCv: false, data: { title: "Hidden" } })];
		await show([{ id: onGeneral.id, title: "Its title there" }]);
		const { entries } = a.cv();
		expect((await a.complete({ cv: { entries: [...entries, { id: picked.id }] } })).status).toBe(200);
		await setUp();
		await tellWebsite(e);
		const { pages } = last().profile;
		const page = pages.find((p: any) => !p.listed && p.entries.some((x: any) => x.id === picked.id));
		// Whom it is for, for the owner's dashboard; their own pages say nothing of the kind, and nothing else about the job goes along.
		expect(page.application).toEqual({ company: expect.any(String), title: expect.any(String), submittedAt: null });
		expect(page.application.company).not.toBe("");
		expect(Object.keys(page).sort()).toEqual(["application", "email", "entries", "headline", "intro", "listed", "path", "sections", "skills"]);
		expect(pages[0].application).toBeUndefined();
		const projects = page.entries.filter((x: any) => x.type === "project").map((x: any) => [x.id, x.data.title, x.pageOnly]);
		expect(projects.slice(0, 2)).toEqual([[picked.id, "Picked", undefined], [onGeneral.id, "Its title there", true]]);
		expect(projects).toContainEqual([other.id, "Other", true]);
		expect(projects.map(([id]: string[]) => id)).not.toContain(hidden.id);
		expect(page.sections).toContain("projects");
		expect(pages[0].entries).toHaveLength(1);
	});

	it("isn't told of a general resume with nothing on it", async () => {
		await show([]);
		await setUp();
		expect((await ok(t, "POST", "/website-hook/send")).problem).toContain("general resume is empty");
		expect(sent).toHaveLength(0);
	});

	it("is tried again until it takes it", async () => {
		await show([{ id: (await entry()).id }]);
		await setUp();
		answer = () => new Response("no", { status: 500 });
		await tellWebsite(e);
		expect(await ok(t, "GET", "/website-hook")).toMatchObject({ problem: "The website answered 500", sentAt: null });
		answer = () => Response.redirect("https://elsewhere.example/", 302);
		expect((await ok(t, "POST", "/website-hook/send")).problem).toBe("The website answered 302");
		answer = () => {
			throw new Error("down");
		};
		await tellWebsite(e);
		expect((await ok(t, "GET", "/website-hook")).problem).toBe("The website didn't answer");
		answer = () => new Response("ok");
		await tellWebsite(e);
		expect((await ok(t, "GET", "/website-hook")).problem).toBe("");
		expect((await ok(t, "POST", "/website-hook/send")).sentAt).toBeGreaterThan(0);
		expect(sent).toHaveLength(5);
	});

	it("keeps its secret with another address, and forgets it when there is none", async () => {
		const { secret } = await setUp();
		expect((await ok(t, "PUT", "/website-hook", { url: "https://site.example/new" })).secret).toBe(secret);
		expect((await call(t, "PUT", "/website-hook", { url: "http://site.example/" })).status).toBe(400);
		expect(await ok(t, "PUT", "/website-hook", { url: "" })).toEqual({ url: "", secret: "", sentAt: null, problem: "" });
		expect((await call(t, "POST", "/website-hook/send")).status).toBe(409);
		expect((await setUp()).secret).not.toBe(secret);
	});
});
