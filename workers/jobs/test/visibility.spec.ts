// What agents know of the profile: all of it, except who can be asked about the owner and the files. What the owner
// deleted has to answer exactly like an id that doesn't exist, on every endpoint, including the ones added to ROUTES later.
import { beforeAll, describe, expect, it } from "vitest";
import { ROUTES } from "../src/api";
import { RIGHTS } from "../src/caller";
import { agent, call, entry, JOB, material, ok, run, send, signIn, uuid } from "./helpers";

const SECRET = "Verschlusssache";

interface Hidden {
	entry: string;
	material: string;
	bullet: string;
	document: string;
}

/** An entry with something of every kind in it, every text marked. */
async function filled(): Promise<Hidden> {
	const t = signIn();
	const e = await entry({ data: { ...JOB, organization: `${SECRET} GmbH`, reference: `${SECRET} person` } });
	const m = await material(e.id, `${SECRET} material`);
	const b = await ok(t, "POST", "/profile/bullets", { entryId: e.id, text: `${SECRET} bullet`, sources: [m.id], skills: [SECRET], angle: SECRET });
	const d = await (await send(t, `/profile/entries/${e.id}/documents?name=${SECRET}.pdf`, new Uint8Array([1, 2]), "application/pdf")).json<{ id: string }>();
	return { entry: e.id, material: m.id, bullet: b.id, document: d.id };
}

let key: string;
let agentId: string;
const hidden: Record<string, Hidden> = {};

beforeAll(async () => {
	({ key, id: agentId } = await agent());
	hidden.deleted = await filled();
	await ok(signIn(), "DELETE", `/profile/entries/${hidden.deleted.entry}`);
});

const ids = () => Object.values(hidden).flatMap((h) => Object.values(h));
const clean = (answer: unknown) => {
	const s = JSON.stringify(answer);
	expect(s).not.toContain(SECRET);
	for (const id of ids()) expect(s).not.toContain(id);
};
/** Bodies that would be fine for a thing the agent may see. */
const BODIES: Record<string, unknown> = {
	"PUT /profile/entries/:id": { data: { organization: "X" } },
	"PUT /profile/bullets/:id": { text: "X" },
	"PUT /profile/languages/:id": { level: "A1" },
	"PUT /profile/material/:id": { text: "X" },
	"PUT /agents/:id": { rights: ["search"] },
};

describe("an agent with every right", () => {
	it("gets the answer of an unknown id for everything deleted, on every endpoint with an id", async () => {
		for (const r of ROUTES.filter((x) => x.path.includes(":id"))) {
			const body = BODIES[`${r.method} ${r.path}`] ?? (r.method === "GET" || r.method === "DELETE" ? undefined : {});
			const ask = (id: string) => call(key, r.method, r.path.replace(":id", id), body);
			const unknown = await ask(uuid());
			expect(unknown.status, `${r.method} ${r.path}`).toBeGreaterThanOrEqual(400);
			for (const id of ids()) expect(await ask(id), `${r.method} ${r.path}`).toEqual(unknown);
		}
	});

	it("doesn't find them in any list", async () => {
		for (const r of ROUTES.filter((x) => x.method === "GET" && !x.path.includes(":id"))) clean((await call(key, "GET", r.path)).data);
		for (const right of RIGHTS) {
			const profile = (await ok((await agent([right])).key, "GET", "/profile")) as object;
			clean(profile);
			expect(JSON.stringify(profile)).not.toContain("counts");
		}
	});

	it("can't add to them, with the same words as for an unknown entry", async () => {
		const add = async (entryId: string) => [
			await call(key, "POST", "/profile/material", { entryId, text: "x" }),
			await call(key, "POST", "/profile/bullets", { entryId, text: "x", sources: [uuid()] }),
		];
		const unknown = await add(uuid());
		expect(unknown.map((a) => a.status)).toEqual([404, 404]);
		for (const h of Object.values(hidden)) expect(await add(h.entry)).toEqual(unknown);
	});

	it("can't cite their material, with the same words as for unknown material", async () => {
		const e = await entry();
		const cite = (id: string) => call(key, "POST", "/profile/bullets", { entryId: e.id, text: "x", sources: [id] });
		const id = uuid();
		const unknown = await cite(id);
		expect(unknown.status).toBe(400);
		for (const h of Object.values(hidden)) {
			const a = await cite(h.material);
			expect({ status: a.status, error: a.data.error.replace(h.material, id) }).toEqual({ status: 400, error: unknown.data.error });
		}
	});

	it("isn't told of a source of a bullet that is gone", async () => {
		const e = await entry();
		const [stays, goes] = [await material(e.id), await material(e.id)];
		const b = await ok(key, "POST", "/profile/bullets", { entryId: e.id, text: "x", sources: [stays.id, goes.id] });
		expect(b.sources).toEqual([stays.id, goes.id]);
		await ok(signIn(), "DELETE", `/profile/material/${goes.id}`);
		expect((await ok(key, "GET", `/profile/entries/${e.id}`)).bullets[0].sources).toEqual([stays.id]);
	});

	it("repeating material learns nothing about what the owner did with it", async () => {
		const e = await entry();
		const say = (text: string) => call(key, "POST", "/profile/material", { entryId: e.id, text });
		for (const change of [{ text: "Edited by the owner" }, null]) {
			const text = uuid();
			const first = await say(text);
			expect(first.status).toBe(201);
			await ok(signIn(), change ? "PUT" : "DELETE", `/profile/material/${first.data.id}`, change ?? undefined);
			expect(await say(text)).toEqual({ status: 200, data: first.data });
		}
	});

	it("never sees or sets a reference, and doesn't lose it for the owner", async () => {
		const e = await entry({ data: { ...JOB, reference: `${SECRET} person` } });
		clean(await ok(key, "GET", `/profile/entries/${e.id}`));
		const changed = await ok(key, "PUT", `/profile/entries/${e.id}`, { data: { organization: "Acme SE" } });
		clean(changed);
		expect(changed.data).toEqual({ organization: "Acme SE", end: null });
		expect((await ok(signIn(), "GET", `/profile/entries/${e.id}`)).data).toEqual({ organization: "Acme SE", end: null, reference: `${SECRET} person` });
		// Refused the same way whether or not there is one.
		const set = (id: string) => call(key, "PUT", `/profile/entries/${id}`, { data: { ...JOB, reference: "x" } });
		const without = await entry();
		expect(await set(e.id)).toEqual(await set(without.id));
		expect((await set(e.id)).status).toBe(403);
		expect((await call(key, "POST", "/profile/entries", { type: "job", onCv: true, data: { ...JOB, reference: "x" } })).status).toBe(403);
	});

	it("never gets a file", async () => {
		const e = await entry();
		const d = await (await send(signIn(), `/profile/entries/${e.id}/documents?name=a.pdf`, new Uint8Array([1]), "application/pdf")).json<{ id: string }>();
		expect((await call(key, "GET", `/profile/documents/${d.id}`)).status).toBe(403);
		expect((await call(signIn(), "GET", `/profile/documents/${d.id}`)).status).toBe(200);
	});

	it("can't change whether an entry may be on a CV", async () => {
		for (const onCv of [true, false]) {
			const e = await entry({ onCv: !onCv });
			expect((await call(key, "PUT", `/profile/entries/${e.id}`, { onCv })).status).toBe(403);
			expect((await ok(signIn(), "GET", `/profile/entries/${e.id}`)).onCv).toBe(!onCv);
		}
	});

	it("sees nothing about the profile, agents or settings in the history, only what is the agents' business", async () => {
		const mine = await run(agentId);
		await ok(key, "POST", "/profile/material", { entryId: null, text: uuid(), runId: mine });
		await ok(signIn(), "PUT", "/settings", { guideText: `${SECRET} ${uuid()}` });
		await ok(signIn(), "POST", "/searches", { note: `Only good ones ${uuid()}` });
		const all = await ok(key, "GET", "/activity");
		clean(all);
		expect(all.activity.length).toBeGreaterThan(0);
		for (const a of all.activity) {
			expect(a.action).toMatch(/^(search|job|company|note|work|run)\./);
			expect(a.canUndo).toBe(false);
			expect(a).not.toHaveProperty("before");
			expect(a).not.toHaveProperty("after");
		}
		// Not through its own run either.
		expect((await ok(key, "GET", `/activity?run=${mine}`)).activity).toEqual([]);
		expect((await ok(signIn(), "GET", `/activity?run=${mine}`)).activity).toHaveLength(1);
	});
});

describe("an agent with any one right", () => {
	it("reads the whole profile, also what is kept off CVs, but not who can be asked or the files", async () => {
		const t = signIn();
		const e = await entry({ onCv: false, data: { ...JOB, reference: `${SECRET} person` } });
		const m = await material(e.id, "Counted the stock");
		await send(t, `/profile/entries/${e.id}/documents?name=${SECRET}.pdf`, new Uint8Array([1]), "application/pdf");
		for (const right of RIGHTS) {
			const profile = await ok((await agent([right])).key, "GET", "/profile");
			clean(profile);
			expect(profile.basics).toHaveProperty("phone");
			expect(profile.entries.find((x: { id: string }) => x.id === e.id)).toMatchObject({ onCv: false, data: JOB, material: [m], bullets: [] });
		}
	});
});
