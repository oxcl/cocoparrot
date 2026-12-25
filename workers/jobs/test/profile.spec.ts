import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { agent, BASE, call, entry, installationId, JOB, lastActivity, material, ok, send, signIn, unique, uuid } from "./helpers";

const t = signIn();
const error = async (method: string, path: string, body: unknown, token = t) => {
	const r = await call(token, method, path, body);
	expect(r.status, JSON.stringify(r.data)).toBe(400);
	return r.data.error as string;
};

describe("basics", () => {
	it("keep what isn't sent, and say what is wrong", async () => {
		await ok(t, "PUT", "/profile/basics", { name: " Kim Beispiel ", email: "kim@example.com", links: [{ label: "Code", url: "https://example.com/kim" }], earliestStart: "in March" });
		const b = await ok(t, "PUT", "/profile/basics", { phone: "+49 000" });
		expect(b).toMatchObject({ name: "Kim Beispiel", email: "kim@example.com", phone: "+49 000", earliestStart: "in March", links: [{ label: "Code", url: "https://example.com/kim" }] });
		expect((await ok(t, "GET", "/profile")).basics).toEqual(b);
		expect(await error("PUT", "/profile/basics", { email: "kim" })).toBe("email isn't an email address");
		expect(await error("PUT", "/profile/basics", { links: [{ label: "x", url: "javascript:alert(1)" }] })).toContain("links[0].url must be a web address");
		expect(await error("PUT", "/profile/basics", { languages: [] })).toContain('no field "languages"');
		expect(await error("PUT", "/profile/basics", { name: 5 })).toBe("name must be text");
	});

	it("intros get ids and keep them; an agent reads them but doesn't write them", async () => {
		const { intros } = await ok(t, "PUT", "/profile/basics", { intros: [{ label: "Short", text: "Hello" }, { label: "Long", text: "Hello there" }] });
		expect(intros.map((i: { id: string }) => i.id)).toEqual([expect.stringMatching(/^[0-9a-f-]{36}$/), expect.stringMatching(/^[0-9a-f-]{36}$/)]);
		const swapped = [intros[1], { ...intros[0], text: "Hi" }];
		expect((await ok(t, "PUT", "/profile/basics", { intros: swapped })).intros).toEqual(swapped);
		expect(await error("PUT", "/profile/basics", { intros: [intros[0], intros[0]] })).toBe("Two intros have the same id");
		const { key } = await agent();
		expect((await ok(key, "GET", "/profile")).basics.intros).toEqual(swapped);
		expect((await call(key, "PUT", "/profile/basics", { intros: [] })).status).toBe(403);
		expect((await ok(key, "PUT", "/profile/basics", { location: "Berlin" })).location).toBe("Berlin");
	});

	it("languages are added, changed and deleted one by one", async () => {
		const l = await call(t, "POST", "/profile/languages", { language: "Dutch", level: "A2" });
		expect(l).toEqual({ status: 201, data: { id: expect.any(String), language: "Dutch", level: "A2" } });
		expect(await ok(t, "PUT", `/profile/languages/${l.data.id}`, { level: "native" })).toEqual({ ...l.data, level: "native" });
		expect(await error("POST", "/profile/languages", { language: "Dutch", level: "C3" })).toContain("A1, A2, B1");
		expect(await ok(t, "DELETE", `/profile/languages/${l.data.id}`)).toEqual({ ok: true });
		expect((await call(t, "DELETE", `/profile/languages/${l.data.id}`)).status).toBe(404);
	});
});

describe("entries", () => {
	it("hold the fields of their type", async () => {
		const all = {
			job: { ...JOB, weeklyHours: 38.5, location: "Köln", reference: "Someone" },
			volunteer: { organization: "Club", start: "2020-01", end: null },
			project: { title: "App", status: "in_progress", links: [{ label: "", url: "https://example.com" }], users: "12 people" },
			education: { degree: "MSc", field: "CS", school: "Uni", location: "Berlin", start: "2020", end: "2023-07", notes: "Part time", coursework: ["Databases"], certificate: "received" },
			writing: { title: "Post", link: "https://example.com/post", date: "2026-02-28" },
		};
		for (const [type, data] of Object.entries(all)) {
			const e = await entry({ type, data });
			expect(e).toMatchObject({ type, onCv: true, data, material: [], bullets: [], documents: [] });
			expect(await ok(t, "GET", `/profile/entries/${e.id}`)).toEqual(e);
		}
	});

	it("say what is wrong with them", async () => {
		const post = (type: string, data: unknown, onCv: unknown = true) => error("POST", "/profile/entries", { type, onCv, data });
		expect(await post("job", {})).toBe("organization is missing");
		expect(await post("job", { organization: "x", start: "2024-13" })).toContain("start must be a month");
		expect(await post("job", { organization: "x", start: "2024-05", end: "2024-01" })).toBe("end is before start");
		expect(await post("job", { organization: "x", degree: "MSc" })).toContain('no field "degree"');
		expect(await post("writing", { title: "x", date: "2026-02-30" })).toContain("date must be a date");
		expect(await post("education", { degree: "x", start: "2020.5" })).toContain("a year like");
		expect(await post("hobby", {})).toContain("type must be one of");
		expect(await post("job", JOB, "public")).toContain("onCv must be true or false");
	});

	it("a PUT of data replaces it whole; a PUT of onCv leaves it", async () => {
		const e = await entry({ data: { ...JOB, location: "Bonn" } });
		expect((await ok(t, "PUT", `/profile/entries/${e.id}`, { onCv: false })).data).toEqual({ ...JOB, location: "Bonn" });
		expect(await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { organization: "B", end: null, location: "" } })).toMatchObject({ onCv: false, data: { organization: "B", end: null } });
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).data).toEqual({ organization: "B", end: null });
	});

	it("hold what the website shows of them", async () => {
		const project = { title: "App", summary: "**Fast**{hl} maps", note: "~16 stars", tags: ["Kotlin"], links: [{ label: "", url: "https://example.com", kind: "live" }], logo: "https://example.com/a.png" };
		expect((await entry({ type: "project", data: project })).data).toEqual(project);
		expect(await error("POST", "/profile/entries", { type: "project", onCv: true, data: { title: "x", logo: "http://example.com/a.png" } })).toContain("https://");
		expect(await error("POST", "/profile/entries", { type: "project", onCv: true, data: { title: "x", links: [{ url: "https://example.com", kind: "code" }] } })).toContain("source, live, other");
		const study = (start: string, end: string) => call(t, "POST", "/profile/entries", { type: "education", onCv: true, data: { degree: "x", start, end } });
		expect((await study("2021-09", "2021")).status).toBe(201);
		expect((await study("2022-01", "2021")).status).toBe(400);
	});

	it("have a summary only the owner writes", async () => {
		const e = await entry({ data: { ...JOB, summary: "Mine" } });
		const { key } = await agent(["manage"]);
		const put = (data: object) => call(key, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, ...data } });
		expect((await put({ summary: "Theirs" })).status).toBe(403);
		expect((await put({ summary: "Mine", location: "Bonn" })).data.data).toMatchObject({ summary: "Mine", location: "Bonn" });
		expect((await put({})).data.data.summary).toBe("Mine");
	});

	it("are listed for the owner with counts", async () => {
		const e = await entry({ onCv: false });
		await material(e.id);
		const gone = await material(e.id);
		await ok(t, "DELETE", `/profile/material/${gone.id}`);
		await ok(t, "POST", "/profile/bullets", { entryId: e.id, text: "x" });
		const listed = (await ok(t, "GET", "/profile")).entries.find((x: { id: string }) => x.id === e.id);
		expect(listed.counts).toEqual({ material: 1, bullets: 1, documents: 0 });
		expect(listed).not.toHaveProperty("material");
	});

	it("an agent that reads the profile gets material and bullets inline, and the general material", async () => {
		const e = await entry();
		const [m, g] = [await material(e.id), await material(null)];
		const b = await ok(t, "POST", "/profile/bullets", { entryId: e.id, text: "x", sources: [m.id, g.id] });
		for (const right of ["jobs", "judge", "research", "write", "mail", "material", "manage"] as const) {
			const p = await ok((await agent([right])).key, "GET", "/profile");
			expect(p.entries.find((x: { id: string }) => x.id === e.id)).toMatchObject({ material: [m], bullets: [b] });
			expect(p.general).toContainEqual(g);
			expect(p.basics).toHaveProperty("visa");
		}
	});

	it("an agent deletes only an entry with nothing in it that is the owner's", async () => {
		const { key } = await agent();
		const del = async (id: string) => (await call(key, "DELETE", `/profile/entries/${id}`)).status;
		const mine = async () => ok(key, "POST", "/profile/entries", { type: "job", onCv: true, data: JOB });
		const withMaterial = await mine();
		await ok(key, "POST", "/profile/material", { entryId: withMaterial.id, text: unique() });
		const withBullet = await mine();
		await ok(t, "POST", "/profile/bullets", { entryId: withBullet.id, text: "x" });
		const withDocument = await mine();
		await send(t, `/profile/entries/${withDocument.id}/documents?name=a`, new Uint8Array([1]), "text/plain");
		for (const e of [withMaterial, withBullet, withDocument]) expect(await del(e.id)).toBe(403);
		const free = await mine();
		const g = await material(null);
		await ok(key, "POST", "/profile/bullets", { entryId: free.id, text: "x", sources: [g.id] });
		expect(await del(free.id)).toBe(200);
		expect(await del(free.id)).toBe(404);
	});
});

describe("ids", () => {
	it("from the owner make a retry find the first row, from an agent they are refused", async () => {
		const e = await entry();
		const { key } = await agent();
		const creates: [string, Record<string, unknown>, string][] = [
			["/profile/languages", { language: "Greek", level: "A1" }, "/profile/languages/"],
			["/profile/entries", { type: "job", onCv: true, data: JOB }, "/profile/entries/"],
			["/profile/material", { entryId: e.id, text: "x" }, "/profile/material/"],
			["/profile/bullets", { entryId: e.id, text: "x" }, "/profile/bullets/"],
		];
		for (const [path, body, one] of creates) {
			const withId = { ...body, id: uuid() };
			// At the same moment, and again later.
			const both = await Promise.all([call(t, "POST", path, withId), call(t, "POST", path, withId)]);
			expect(both.map((r) => r.status).sort(), path).toEqual([200, 201]);
			expect(both[0].data).toEqual(both[1].data);
			expect(both[0].data.id).toBe(withId.id);
			const { id } = await lastActivity();
			expect(await call(t, "POST", path, withId)).toEqual({ status: 200, data: both[0].data });
			expect((await lastActivity()).id).toBe(id);
			await ok(t, "DELETE", one + withId.id);
			expect((await call(t, "POST", path, withId)).status, path).toBe(409);
			expect((await call(key, "POST", path, { ...withId, id: uuid() })).status, path).toBe(400);
			expect(await error("POST", path, { ...withId, id: "1" })).toContain("id must be a UUID");
		}
	});
});

describe("material", () => {
	it("is the owner's, in their words", async () => {
		const m = await call(t, "POST", "/profile/material", { entryId: null, text: "  Likes hard problems \n" });
		expect(m).toEqual({ status: 201, data: { id: expect.any(String), entryId: null, text: "Likes hard problems", addedBy: "owner", source: null, createdAt: expect.any(Number), updatedAt: expect.any(Number) } });
		expect((await ok(t, "GET", "/profile")).general).toContainEqual(m.data);
		expect(await error("POST", "/profile/material", { text: "x" })).toContain("entryId is missing");
		expect(await error("POST", "/profile/material", { entryId: null, text: " " })).toBe("text is missing");
		expect(await error("POST", "/profile/material", { entryId: null, text: "x", source: { link: "https://example.com" } })).toBe("source is only for agents");
		await ok(t, "POST", "/profile/material", { entryId: null, text: "é".repeat(50_000) });
		expect(await error("POST", "/profile/material", { entryId: null, text: "x".repeat(50_001) })).toContain("at most 50000");
	});

	it("the owner may add the same twice; an agent repeating itself adds nothing", async () => {
		const e = await entry();
		const text = unique();
		const twice = [await material(e.id, text), await material(e.id, text)];
		expect(twice[0].id).not.toBe(twice[1].id);
		const [a, b] = [await agent(["material"]), await agent(["material"])];
		const say = (key: string, entryId: string | null, words = text) => call(key, "POST", "/profile/material", { entryId, text: words, source: { repository: "coco", commit: "abc" } });
		const first = await say(a.key, e.id);
		expect(first).toMatchObject({ status: 201, data: { addedBy: a.name, source: { repository: "coco", commit: "abc" } } });
		const { id } = await lastActivity();
		expect(await say(a.key, e.id, `  ${text}\n`)).toEqual({ status: 200, data: first.data });
		expect((await lastActivity()).id).toBe(id);
		const parallel = `${text} again`;
		const many = await Promise.all([1, 2, 3, 4].map(() => say(a.key, e.id, parallel)));
		expect(many.filter((r) => r.status === 201)).toHaveLength(1);
		expect(new Set(many.map((r) => r.data.id)).size).toBe(1);
		// Elsewhere, and from another agent, it is something else.
		expect((await say(a.key, null)).status).toBe(201);
		expect((await say(b.key, e.id)).status).toBe(201);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).material).toHaveLength(5);
	});

	it("an agent can neither edit nor delete it, not even its own", async () => {
		const { key } = await agent();
		const own = await ok(key, "POST", "/profile/material", { entryId: null, text: unique() });
		for (const m of [own, await material(null)]) {
			expect((await call(key, "PUT", `/profile/material/${m.id}`, { text: "changed" })).status).toBe(403);
			expect((await call(key, "DELETE", `/profile/material/${m.id}`)).status).toBe(403);
			expect((await ok(t, "GET", "/profile")).general).toContainEqual(m);
		}
		expect(await error("POST", "/profile/material", { entryId: null, text: "x", id: uuid() }, key)).toContain("id");
	});

	it("the owner's edits and moves never collide with what an agent said before", async () => {
		const e = await entry();
		const { key } = await agent();
		const say = (text: string, entryId = e.id) => ok(key, "POST", "/profile/material", { entryId, text });
		const [x, y] = [await say("x"), await say("y")];
		expect(await ok(t, "PUT", `/profile/material/${y.id}`, { text: "x" })).toMatchObject({ id: y.id, text: "x" });
		expect((await ok(t, "PUT", `/profile/material/${x.id}`, { entryId: null })).entryId).toBeNull();
		expect((await call(t, "PUT", `/profile/material/${x.id}`, { entryId: uuid() })).status).toBe(404);
	});
});

describe("bullets", () => {
	it("of an agent need sources of the same entry or the general material", async () => {
		const { key } = await agent();
		const [e, other] = [await entry(), await entry()];
		const [own, general, elsewhere, gone] = [await material(e.id), await material(null), await material(other.id), await material(e.id)];
		await ok(t, "DELETE", `/profile/material/${gone.id}`);
		const add = (sources?: unknown) => call(key, "POST", "/profile/bullets", { entryId: e.id, text: "Built", skills: ["Go", " ", "Go"], sources });
		expect(await add([own.id, general.id, own.id])).toMatchObject({ status: 201, data: { author: "ai", draft: null, skills: ["Go"], sources: [own.id, general.id], angle: "" } });
		for (const bad of [undefined, [], [elsewhere.id], [gone.id], [uuid()], ["x"], "x"]) expect((await add(bad)).status, JSON.stringify(bad)).toBe(400);
	});

	it("of the owner are out of an agent's reach; its own are not, until rewritten", async () => {
		const { key } = await agent();
		const e = await entry();
		const m = await material(e.id);
		const owners = await ok(t, "POST", "/profile/bullets", { entryId: e.id, text: "Mine" });
		const draft = await ok(key, "POST", "/profile/bullets", { entryId: e.id, text: "Draft", sources: [m.id] });
		const refused = async (id: string) => {
			for (const change of [{ text: "x" }, { skills: ["x"] }, { angle: "x" }]) expect((await call(key, "PUT", `/profile/bullets/${id}`, change)).status).toBe(403);
			expect((await call(key, "DELETE", `/profile/bullets/${id}`)).status).toBe(403);
		};
		await refused(owners.id);
		expect(await ok(key, "PUT", `/profile/bullets/${draft.id}`, { text: "Draft 2" })).toMatchObject({ author: "ai", text: "Draft 2", draft: null });
		// Tagging it, or saving the same text, doesn't make it the owner's.
		expect(await ok(t, "PUT", `/profile/bullets/${draft.id}`, { text: " Draft 2 ", angle: "ops" })).toMatchObject({ author: "ai", angle: "ops" });
		expect(await ok(t, "PUT", `/profile/bullets/${draft.id}`, { text: "My words" })).toMatchObject({ author: "owner", text: "My words", draft: "Draft 2" });
		expect(await lastActivity()).toMatchObject({ action: "bullet.rewrite", before: { author: "ai" }, after: { author: "owner" } });
		await refused(draft.id);
		expect(await ok(t, "PUT", `/profile/bullets/${draft.id}`, { text: "My better words" })).toMatchObject({ draft: "Draft 2" });
		const own = await ok(key, "POST", "/profile/bullets", { entryId: e.id, text: "Another", sources: [m.id] });
		await ok(key, "DELETE", `/profile/bullets/${own.id}`);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).bullets.map((b: { id: string }) => b.id)).toEqual([owners.id, draft.id]);
	});
});

describe("documents", () => {
	const PDF = new Uint8Array([37, 80, 68, 70, 0, 255]);
	const download = (id: string) => SELF.fetch(`${BASE}/api/profile/documents/${id}`, { headers: { authorization: `Bearer ${t}` } });

	it("are stored and come back as a download", async () => {
		const e = await entry();
		const r = await send(t, `/profile/entries/${e.id}/documents?name=${encodeURIComponent('C:\\x\\Zeugnis "Köln".html')}`, PDF, "text/html; charset=utf-8");
		expect(r.status).toBe(201);
		const d = await r.json<{ id: string }>();
		expect(d).toEqual({ id: expect.any(String), entryId: e.id, name: 'Zeugnis "Köln".html', mime: "text/html", size: 6, createdAt: expect.any(Number) });
		const file = await download(d.id);
		expect(new Uint8Array(await file.arrayBuffer())).toEqual(PDF);
		expect(file.headers.get("content-disposition")).toBe(`attachment; filename="Zeugnis _K_ln_.html"; filename*=UTF-8''Zeugnis%20%22K%C3%B6ln%22.html`);
		expect(file.headers.get("x-content-type-options")).toBe("nosniff");
		expect(file.headers.get("cache-control")).toBe("no-store");
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).documents).toEqual([d]);
		await ok(t, "DELETE", `/profile/documents/${d.id}`);
		expect((await download(d.id)).status).toBe(404);
	});

	it("a retry stores nothing twice, and a refused upload nothing at all", async () => {
		const e = await entry();
		const files = async () => (await env.FILES.list({ prefix: "documents/" })).objects.length;
		const before = await files();
		const id = uuid();
		const up = (to = e.id, bytes = PDF, name = "a.pdf") => send(t, `/profile/entries/${to}/documents?id=${id}&name=${name}`, bytes, "application/pdf");
		const both = await Promise.all([up(), up()]);
		expect(both.map((r) => r.status).sort()).toEqual([200, 201]);
		expect((await up()).status).toBe(200);
		expect(await files()).toBe(before + 1);
		expect((await up(uuid())).status).toBe(404);
		expect((await send(t, `/profile/entries/${e.id}/documents`, PDF, "application/pdf")).status).toBe(400);
		expect((await send(t, `/profile/entries/${e.id}/documents?name=a`, new Uint8Array(), "application/pdf")).status).toBe(400);
		expect((await send(t, `/profile/entries/${e.id}/documents?name=a`, new Uint8Array(20 * 1024 * 1024 + 1), "application/pdf")).status).toBe(413);
		expect(await files()).toBe(before + 1);
	});
});
