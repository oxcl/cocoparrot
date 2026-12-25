import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { agent, application, BASE, call, entry, lastActivity, material, ok, signIn, undo, unique, uuid, LETTER } from "./helpers";
import { readPdf } from "./pdf";

const t = signIn();
const list = async () => (await ok(t, "GET", "/resumes")).resumes;
const add = (over: object = {}) => ok(t, "POST", "/resumes", { name: `Resume ${unique()}`, ...over });
const bullet = (entryId: string, text = `Mine ${unique()}`) => ok(t, "POST", "/profile/bullets", { entryId, text });
const refused = async (token: string, method: string, path: string, body?: object) => {
	const r = await call(token, method, path, body);
	expect(r.status).toBeGreaterThanOrEqual(400);
	return `${r.status} ${r.data.error}`;
};

describe("resumes", () => {
	it("always have a general one, first, that is the main page", async () => {
		const [general, ...rest] = await list();
		expect(general).toMatchObject({ general: true, path: "/" });
		expect(rest.some((r: any) => r.general)).toBe(false);
		expect(await refused(t, "DELETE", `/resumes/${general.id}`)).toContain("409");
		expect(await refused(t, "PUT", `/resumes/${general.id}`, { path: "" })).toContain("409");
		expect((await ok(t, "PUT", `/resumes/${general.id}`, { path: "/", headline: "Engineer" })).headline).toBe("Engineer");
	});

	it("take only what may be on a CV, in the owner's words", async () => {
		const [e, off] = [await entry(), await entry({ onCv: false })];
		const own = await bullet(e.id);
		const { key } = await agent(["manage"]);
		const draft = await ok(key, "POST", "/profile/bullets", { entryId: e.id, text: "Draft", sources: [(await material(e.id)).id] });
		const bad = (entries: object[]) => refused(t, "POST", "/resumes", { name: "x", entries });
		expect(await bad([{ id: off.id }])).toContain("kept off CVs");
		expect(await bad([{ id: e.id, bullets: [draft.id] }])).toContain("hasn't rewritten");
		expect(await bad([{ id: e.id, bullets: [own.id, own.id] }])).toContain("already");
		expect(await bad([{ id: e.id }, { id: e.id }])).toContain("already");
		expect(await bad([{ id: uuid() }])).toContain("there is no entry");
		expect(await bad([{ id: e.id, coursework: ["Alchemy"] }])).toContain("coursework");
		expect(await refused(t, "POST", "/resumes", { name: "x", introId: uuid() })).toContain("basics.intros");
		expect(await refused(t, "POST", "/resumes", { name: "x", skillGroups: [{ id: uuid(), items: [] }] })).toContain("no group of skills");
		expect(await refused(t, "POST", "/resumes", {})).toContain("name is missing");
		for (const path of ["backend", "/", "/Back end", "//x", "/a/b"]) expect(await refused(t, "POST", "/resumes", { name: "x", path })).toContain("400");
	});

	it("can still be saved when something on them is gone, and have it again when it is back", async () => {
		const [e, other] = [await entry(), await entry()];
		const [one, two] = [await bullet(e.id), await bullet(e.id)];
		const r = await add({ entries: [{ id: e.id, bullets: [one.id, two.id] }, { id: other.id }] });
		await ok(t, "DELETE", `/profile/bullets/${one.id}`);
		await ok(t, "DELETE", `/profile/entries/${other.id}`);
		expect((await ok(t, "PUT", `/resumes/${r.id}`, { headline: "New" })).entries).toEqual(r.entries);
		expect((await ok(t, "PUT", `/resumes/${r.id}`, { entries: r.entries })).entries).toEqual([{ id: e.id, bullets: [two.id] }]);
	});

	it("are one per page, also after an undo", async () => {
		const path = `/${unique()}`;
		const r = await add({ path });
		expect(await refused(t, "POST", "/resumes", { name: "x", path })).toContain("409");
		await ok(t, "DELETE", `/resumes/${r.id}`);
		const { id } = await lastActivity();
		const next = await add({ path });
		expect((await undo(id)).status).toBe(409);
		await ok(t, "PUT", `/resumes/${next.id}`, { path: "" });
		expect((await undo(id)).status).toBe(200);
		expect((await list()).find((x: any) => x.id === r.id).path).toBe(path);
	});

	it("are read by every agent and changed by those that manage", async () => {
		const [reader, manager] = [await agent(["work"]), await agent(["manage"])];
		const r = await add();
		expect((await ok(reader.key, "GET", "/resumes")).resumes.length).toBeGreaterThan(1);
		expect(await refused(reader.key, "PUT", `/resumes/${r.id}`, { headline: "x" })).toContain("403");
		expect((await ok(manager.key, "PUT", `/resumes/${r.id}`, { headline: "Backend Developer" })).headline).toBe("Backend Developer");
		expect(await refused(manager.key, "GET", `/resumes/${r.id}/cv.pdf`)).toContain("403");
	});

	it("are files made from the profile as it is", async () => {
		await ok(t, "PUT", "/profile/basics", { name: "Robin Example" });
		const e = await entry();
		const b = await bullet(e.id, "Made it **twice as fast**{hl}");
		const r = await add({ headline: "Backend Developer", entries: [{ id: e.id, bullets: [b.id] }] });
		const text = async () => {
			const res = await SELF.fetch(`${BASE}/api/resumes/${r.id}/cv.pdf`, { headers: { authorization: `Bearer ${t}` } });
			expect(res.headers.get("content-type")).toBe("application/pdf");
			return (await readPdf(new Uint8Array(await res.arrayBuffer()))).text;
		};
		expect(await text()).toMatch(/Robin Example\s+Backend Developer[^]*Made it twice as fast/);
		await ok(t, "PUT", `/profile/bullets/${b.id}`, { text: "Made it faster" });
		expect(await text()).toContain("Made it faster");
		expect(await refused(t, "GET", `/resumes/${(await add()).id}/cv.pdf`)).toContain("409");
	});
});

describe("the CV for a job", () => {
	it("starts from the general resume and says for itself what is different", async () => {
		const [group, kotlin, git] = [uuid(), uuid(), uuid()];
		await ok(t, "PUT", "/profile/basics", { skillGroups: [{ id: group, name: "Tools", items: [{ id: kotlin, name: "Kotlin" }, { id: git, name: "Git" }] }] });
		const [general] = await list();
		await ok(t, "PUT", `/resumes/${general.id}`, { headline: "Engineer", skillGroups: [{ id: group, items: [git] }], sections: ["skills", "experience"] });
		const a = await application();
		const w = await a.claim();
		expect(w.resumes[0]).toMatchObject({ id: general.id, headline: "Engineer" });
		const send = (cv: object) => call(a.key, "POST", `/work/${w.id}/complete`, { claim: w.claim, letter: LETTER, cv: { ...a.cv(), ...cv } });
		expect((await send({ skillGroups: [{ id: group, items: [uuid()] }] })).status).toBe(400);
		expect((await send({ headline: "Android Developer" })).status).toBe(200);
		expect((await a.get()).cv).toMatchObject({ headline: "Android Developer", sections: ["skills", "experience"], skillGroups: [{ id: group, name: "Tools", items: [{ id: git, name: "Git" }] }] });
	});
});
