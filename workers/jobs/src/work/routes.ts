import { agentOf, idOf, made, readWrite, type Route } from "../router";
import { closeRun, getRun, openRun } from "../runs";
import { claimWork, completeWork, kindOf, KINDS, listWork, releaseWork, WORK_KINDS } from "./claims";
import { CLAIM_MS } from "./lifecycle";

export const workRoutes: Route[] = [
	{
		method: "GET",
		path: "/work",
		access: WORK_KINDS,
		tool: "list_work",
		guide: "Your inbox: what waits and this key may do, the highest priority first, then the freshest job. Ask as often as every few minutes: { work: [{ id, kind, job, company, createdAt, attempts }] }",
		handle: async (c) => c.json({ work: await listWork(c.env, c.var.caller) }),
	},
	{
		method: "POST",
		path: "/work/:id/claim",
		access: WORK_KINDS,
		tool: "claim_work",
		guide: `Takes a piece of work for ${CLAIM_MS / 3_600_000} hours. Answers { work, claim, expiresAt } and everything needed to do it. Needs no body`,
		handle: async (c) => c.json(await claimWork(c.env, agentOf(c), idOf(c))),
	},
	{
		method: "POST",
		path: "/work/:id/complete",
		access: WORK_KINDS,
		tool: "complete_work",
		guide: "Hands in the result: claim and the fields of the kind of work (see The work)",
		takes: ["claim"],
		alsoTakes: (agent) => Object.assign({}, ...WORK_KINDS.filter((kind) => agent.rights.has(kind)).map((kind) => KINDS[kind].fields)),
		handle: async (c) => {
			const kind = await kindOf(c.env, agentOf(c), idOf(c));
			const { body, runId } = await readWrite(c, Object.keys(kind.fields));
			return c.json(await completeWork(c.env, agentOf(c), idOf(c), body, runId));
		},
	},
	{
		method: "POST",
		path: "/work/:id/release",
		access: WORK_KINDS,
		tool: "release_work",
		guide: "Gives work back that you can't finish. problem says what went wrong, for the next one and the owner",
		takes: ["claim", "problem"],
		handle: async (c) => {
			const agent = agentOf(c);
			const { body, runId } = await readWrite(c);
			await releaseWork(c.env, agent, idOf(c), body, runId);
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/runs",
		access: "any",
		tool: "open_run",
		guide: "Opens a run, or answers the one you opened with this key before. key: your own name for it, such as 2027-01-08 morning; purpose: what it is for, in one line. Answers { run }",
		takes: ["key", "purpose"],
		aboutRuns: true,
		handle: async (c) => {
			const agent = agentOf(c);
			const { value, created } = await openRun(c.env, agent, (await readWrite(c)).body);
			return made(c, { value: { run: value }, created });
		},
	},
	{
		method: "GET",
		path: "/runs/:id",
		access: ["manage"],
		tool: "read_run",
		guide: "One run, with what it came to",
		handle: async (c) => c.json(await getRun(c.env, idOf(c))),
	},
	{
		method: "POST",
		path: "/runs/:id/close",
		access: "any",
		tool: "close_run",
		guide: "Closes your run. looked and found: how many jobs you looked at and saved; skipped: [{ title, company, url?, reason }], those you didn't save, each with a reason; problems: what went wrong, or an empty text. Answers { run }",
		takes: ["looked", "found", "skipped", "problems"],
		aboutRuns: true,
		handle: async (c) => {
			const agent = agentOf(c);
			return c.json({ run: await closeRun(c.env, agent, idOf(c), (await readWrite(c)).body) });
		},
	},
];
