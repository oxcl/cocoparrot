import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { agent, call, entry, JOB, job, lastActivity, material, ok, send, signIn, undo, uuid } from "./helpers";

/** Undoes the newest change and answers the undo's own activity. */
async function undoLast() {
	const last = await lastActivity();
	expect(last.canUndo, last.action).toBe(true);
	const r = await undo(last.id);
	expect(r.status, JSON.stringify(r.data)).toBe(200);
	const after = (await ok(signIn(), "GET", "/activity")).activity;
	expect(after[0]).toEqual(r.data.activity);
	const original = after.find((a: { id: number }) => a.id === last.id);
	expect(original).toMatchObject({ canUndo: false });
	expect(original.undoneAt).toBeGreaterThan(0);
	return r.data.activity;
}

interface Case {
	/** The state that has to come back, or null when the thing is gone. */
	read(): Promise<unknown>;
	add?(): Promise<unknown>;
	edit?(): Promise<unknown>;
	remove?(): Promise<unknown>;
}

const t = signIn();
const get = (path: string) => async () => {
	const r = await call(t, "GET", path);
	return r.status === 404 ? null : r.data;
};
/** Without the time of the last change, which an undo moves on. */
const stable = (v: unknown): unknown => JSON.parse(JSON.stringify(v, (k, x) => (k === "updatedAt" ? undefined : x)) ?? "null");

/** One of each target. `add` runs first where there is one, and the parent exists before. */
const CASES: Record<string, () => Promise<Case>> = {
	job: async () => {
		const j = await job();
		const read = async () => {
			const { nextStep, activity, ...rest } = await ok(t, "GET", `/jobs/${j.id}`);
			return rest;
		};
		const facts = { title: "Lead", company: `Other ${uuid()}`, location: "Köln", salary: "1", language: "German", visa: "x", deadline: "2027-02-01", postedOn: null, url: `https://example.com/${uuid()}`, posting: `New text ${uuid()}` };
		return { read, edit: () => ok(t, "PUT", `/jobs/${j.id}`, facts) };
	},
	note: async () => {
		const [j, id] = [await job(), uuid()];
		return {
			read: async () => (await ok(t, "GET", `/jobs/${j.id}`)).notes[0] ?? null,
			add: () => ok(t, "POST", `/jobs/${j.id}/notes`, { id, text: "Ask about remote" }),
			edit: () => ok(t, "PUT", `/notes/${id}`, { text: "Ask about remote work" }),
			remove: () => ok(t, "DELETE", `/notes/${id}`),
		};
	},
	basics: async () => ({
		read: async () => (await ok(t, "GET", "/profile")).basics,
		edit: () => ok(t, "PUT", "/profile/basics", { name: `N ${uuid()}`, links: [{ label: "Code", url: `https://example.com/${uuid()}` }], intros: [{ label: "Short", text: uuid() }] }),
	}),
	searchLists: async () => ({ read: get("/search"), edit: () => ok(t, "PUT", "/search", { companies: [uuid()], avoid: ["x", uuid()] }) }),
	search: async () => {
		const id = uuid();
		return {
			read: async () => (await ok(t, "GET", "/search")).searches.find((s: { id: string }) => s.id === id) ?? null,
			add: () => ok(t, "POST", "/searches", { id, kinds: ["IT"], pay: { amount: 5, currency: "EUR", per: "hour" } }),
			edit: () => ok(t, "PUT", `/searches/${id}`, { kinds: [], workplace: "remote", countries: ["Chile"], pay: null, sponsor: true, enabled: false, note: uuid() }),
			remove: () => ok(t, "DELETE", `/searches/${id}`),
		};
	},
	settings: async () => ({ read: get("/settings"), edit: () => ok(t, "PUT", "/settings", { websiteUrl: `https://example.com/${uuid()}`, mailDomain: `${uuid()}.example.com`, guideText: uuid() }) }),
	language: async () => {
		const id = uuid();
		return {
			read: async () => (await ok(t, "GET", "/profile")).basics.languages.find((l: { id: string }) => l.id === id) ?? null,
			add: () => ok(t, "POST", "/profile/languages", { id, language: "German", level: "B1" }),
			edit: () => ok(t, "PUT", `/profile/languages/${id}`, { level: "B2" }),
			remove: () => ok(t, "DELETE", `/profile/languages/${id}`),
		};
	},
	entry: async () => {
		const id = uuid();
		return {
			read: get(`/profile/entries/${id}`),
			add: () => ok(t, "POST", "/profile/entries", { id, type: "job", onCv: true, data: { ...JOB, reference: "R" } }),
			edit: () => ok(t, "PUT", `/profile/entries/${id}`, { onCv: false, data: { organization: "Ärger \"&\" Söhne", weeklyHours: 20.5, location: "Köln" } }),
			remove: () => ok(t, "DELETE", `/profile/entries/${id}`),
		};
	},
	project: async () => {
		const id = uuid();
		return {
			read: get(`/profile/entries/${id}`),
			add: () => ok(t, "POST", "/profile/entries", { id, type: "project", onCv: true, data: { title: "P", links: [{ label: "é", url: "https://example.com/a?b=1&c=2" }] } }),
			edit: () => ok(t, "PUT", `/profile/entries/${id}`, { data: { title: "P", status: "shipped", links: [{ label: "", url: "https://example.com/b" }] } }),
			remove: () => ok(t, "DELETE", `/profile/entries/${id}`),
		};
	},
	material: async () => {
		const [e, other, id] = [await entry(), await entry(), uuid()];
		return {
			read: async () => [...(await ok(t, "GET", `/profile/entries/${e.id}`)).material, ...(await ok(t, "GET", `/profile/entries/${other.id}`)).material][0] ?? null,
			add: () => ok(t, "POST", "/profile/material", { id, entryId: e.id, text: "Did it" }),
			edit: () => ok(t, "PUT", `/profile/material/${id}`, { text: "Did it well", entryId: other.id }),
			remove: () => ok(t, "DELETE", `/profile/material/${id}`),
		};
	},
	bullet: async () => {
		const [e, id] = [await entry(), uuid()];
		return {
			read: async () => (await ok(t, "GET", `/profile/entries/${e.id}`)).bullets[0] ?? null,
			add: () => ok(t, "POST", "/profile/bullets", { id, entryId: e.id, text: "Built", skills: ["TypeScript"], angle: "backend" }),
			edit: () => ok(t, "PUT", `/profile/bullets/${id}`, { text: "Built it", skills: ["Go", "SQL"], angle: "" }),
			remove: () => ok(t, "DELETE", `/profile/bullets/${id}`),
		};
	},
	document: async () => {
		const [e, id] = [await entry(), uuid()];
		return {
			read: async () => (await ok(t, "GET", `/profile/entries/${e.id}`)).documents[0] ?? null,
			add: async () => expect((await send(t, `/profile/entries/${e.id}/documents?name=a.pdf&id=${id}`, new Uint8Array([7]), "application/pdf")).status).toBe(201),
			remove: () => ok(t, "DELETE", `/profile/documents/${id}`),
		};
	},
};

describe("undo and redo", () => {
	for (const [name, make] of Object.entries(CASES)) {
		it(`${name}: every kind of change goes back and forth`, async () => {
			const c = await make();
			for (const step of ["add", "edit", "remove"] as const) {
				if (!c[step]) continue;
				const before = stable(await c.read());
				await c[step]();
				const after = stable(await c.read());
				expect(after).not.toEqual(before);
				const { summary } = await lastActivity();

				expect(await undoLast()).toMatchObject({ actor: "owner", summary: `Undid: ${summary}` });
				expect(stable(await c.read())).toEqual(before);
				const redo = await undoLast();
				expect(redo.summary).toBe(`Redid: ${summary}`);
				expect(redo.action).toMatch(/\.redo$/);
				expect(stable(await c.read())).toEqual(after);
				expect((await undoLast()).summary).toBe(`Undid: ${summary}`);
				expect(stable(await c.read())).toEqual(before);
				await undoLast();
				expect(stable(await c.read())).toEqual(after);
			}
		});
	}

	it("writes down only the fields that changed", async () => {
		const e = await entry();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, title: "Lead" } });
		expect(await lastActivity()).toMatchObject({ action: "entry.edit", kind: "other", before: { title: "Engineer" }, after: { title: "Lead" } });
		expect(Object.keys((await lastActivity()).after!)).toEqual(["title"]);
		const { id } = await lastActivity();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { onCv: true, data: { ...JOB, title: "Lead" } });
		expect((await lastActivity()).id).toBe(id);
	});

	it("leaves other fields alone: the later change of another field stays", async () => {
		const e = await entry();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, title: "Lead" } });
		const title = await lastActivity();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, title: "Lead", location: "Bonn" } });
		expect((await undo(title.id)).status).toBe(200);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).data).toMatchObject({ title: "Engineer", location: "Bonn" });
	});

	it("refuses when a field was changed since, and changes nothing then", async () => {
		const e = await entry();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, title: "Lead", location: "Bonn" } });
		const first = await lastActivity();
		await ok(t, "PUT", `/profile/entries/${e.id}`, { data: { ...JOB, title: "Head", location: "Bonn" } });
		const second = await lastActivity();
		expect(await undo(first.id)).toEqual({ status: 409, data: { error: "This can't be undone: it was changed since then" } });
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).data).toMatchObject({ title: "Head", location: "Bonn" });
		expect(await lastActivity()).toEqual(second);
		// Once the later change is undone, the earlier one can be.
		expect((await undo(second.id)).status).toBe(200);
		expect((await undo(first.id)).status).toBe(200);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).data.title).toBe("Engineer");
	});

	it("refuses a second time, a change of something deleted since, and an unknown activity", async () => {
		const m = await material(null);
		await ok(t, "PUT", `/profile/material/${m.id}`, { text: "new" });
		const { id } = await lastActivity();
		expect((await undo(id)).status).toBe(200);
		expect((await undo(id)).data.error).toBe("This was undone already");
		await ok(t, "PUT", `/profile/material/${m.id}`, { text: "newer" });
		const edit = await lastActivity();
		await ok(t, "DELETE", `/profile/material/${m.id}`);
		expect((await undo(edit.id)).status).toBe(409);
		expect((await undo(999_999_999)).status).toBe(404);
		expect((await call(t, "POST", "/activity/abc/undo")).status).toBe(404);
	});

	it("only one of two undos at the same time takes effect", async () => {
		const m = await material(null);
		await ok(t, "PUT", `/profile/material/${m.id}`, { text: "new" });
		const { id } = await lastActivity();
		const both = await Promise.all([undo(id), undo(id)]);
		expect(both.map((r) => r.status).sort()).toEqual([200, 409]);
	});

	it("brings an entry back with everything that was in it, and nothing back into a deleted entry", async () => {
		const e = await entry();
		const m = await material(e.id);
		await ok(t, "DELETE", `/profile/material/${m.id}`);
		const gone = await lastActivity();
		const kept = await material(e.id);
		await ok(t, "DELETE", `/profile/entries/${e.id}`);
		const entryGone = await lastActivity();
		expect((await undo(gone.id)).data.error).toContain("Bring the entry back first");
		expect((await undo(entryGone.id)).status).toBe(200);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).material.map((x: { id: string }) => x.id)).toEqual([kept.id]);
		expect((await undo(gone.id)).status).toBe(200);
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).material).toHaveLength(2);
	});

	it("doesn't move material back into an entry that is deleted", async () => {
		const e = await entry();
		const m = await material(e.id);
		await ok(t, "PUT", `/profile/material/${m.id}`, { entryId: null });
		const move = await lastActivity();
		await ok(t, "DELETE", `/profile/entries/${e.id}`);
		expect((await undo(move.id)).status).toBe(409);
	});

	it("lets the owner undo what an agent did", async () => {
		const a = await agent();
		const e = await entry();
		await ok(a.key, "PUT", `/profile/entries/${e.id}`, { data: { organization: "Wrong" } });
		expect(await lastActivity()).toMatchObject({ actor: a.name, canUndo: true });
		await undoLast();
		expect((await ok(t, "GET", `/profile/entries/${e.id}`)).data).toEqual(JOB);
	});
});

describe("a rewritten bullet", () => {
	/** An agent's bullet with its Rewrite item, for a job with this status. */
	async function drafted(status: string) {
		const a = await agent();
		const e = await entry();
		const m = await material(e.id);
		const b = await ok(a.key, "POST", "/profile/bullets", { entryId: e.id, text: "Draft", sources: [m.id] });
		const job = uuid();
		await env.DB.batch([
			env.DB.prepare("INSERT INTO jobs_jobs (id, title, source, status, found_by, created_at, updated_at) VALUES (?, 'J', 'x', ?, 'owner', 1, 1)").bind(job, status),
			env.DB.prepare("INSERT INTO jobs_cvs (job_id, entries, updated_at) VALUES (?, ?, 1)").bind(job, JSON.stringify([{ id: e.id, bullets: [b.id] }])),
			env.DB.prepare("INSERT INTO jobs_items (id, key, type, section, job_id, ref_id, state, created_at) VALUES (?, ?, 'rewrite', 'todo', ?, ?, 'open', 1)").bind(uuid(), `rewrite:${b.id}`, job, b.id),
		]);
		const item = () => env.DB.prepare("SELECT state, closed_at IS NOT NULL AS closed FROM jobs_items WHERE key = ?").bind(`rewrite:${b.id}`).first();
		const bullet = async () => (await ok(t, "GET", `/profile/entries/${e.id}`)).bullets[0];
		return { b, item, bullet };
	}

	it("becomes a draft again and its item opens again", async () => {
		const { b, item, bullet } = await drafted("preparing");
		await ok(t, "PUT", `/profile/bullets/${b.id}`, { skills: ["Go"] });
		expect(await item()).toEqual({ state: "open", closed: 0 });
		expect(await ok(t, "PUT", `/profile/bullets/${b.id}`, { text: "Mine" })).toMatchObject({ author: "owner", text: "Mine", draft: "Draft" });
		expect(await item()).toEqual({ state: "done", closed: 1 });
		await undoLast();
		expect(await bullet()).toMatchObject({ author: "ai", text: "Draft", draft: null, skills: ["Go"] });
		expect(await item()).toEqual({ state: "open", closed: 0 });
		await undoLast();
		expect(await bullet()).toMatchObject({ author: "owner", text: "Mine", draft: "Draft" });
		expect(await item()).toEqual({ state: "done", closed: 1 });
	});

	it("takes its item with it when it is deleted, and back", async () => {
		const { b, item } = await drafted("ready");
		await ok(t, "DELETE", `/profile/bullets/${b.id}`);
		expect(await item()).toEqual({ state: "cancelled", closed: 1 });
		await undoLast();
		expect(await item()).toEqual({ state: "open", closed: 0 });
	});

	it("opens nothing for a job that has been sent", async () => {
		const { b, item } = await drafted("submitted");
		await ok(t, "PUT", `/profile/bullets/${b.id}`, { text: "Mine" });
		await undoLast();
		expect(await item()).toEqual({ state: "done", closed: 1 });
	});
});
