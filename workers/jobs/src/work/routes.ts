import { agentOf, idOf, made, readWrite, type Route } from "../router";
import { closeRun, getRun, openRun } from "../runs";
import { BATCH, completeWork, kindOf, KINDS, nextWork, releaseWork } from "./claims";
import { CLAIM_MS } from "./lifecycle";

export const workRoutes: Route[] = [
	{
		method: "POST",
		path: "/work/next",
		access: ["work"],
		tool: "next_work",
		guide: `What you do next, chosen for you: up to ${BATCH.judge} jobs to judge, up to ${BATCH.research} companies to research, one application to write, or the messages to the people of one job, yours for ${CLAIM_MS / 3_600_000} hours. Answers { kind, how (what to do, the rules, the fields of the result, an example), rules (the owner's words), everything needed, work: [{ id, claim, expiresAt, … }], left (how much waits after this), then }. What you haven't handed in yet comes again. With kind null nothing is left. Needs no body`,
		handle: async (c) => c.json(await nextWork(c.env, agentOf(c))),
	},
	{
		method: "POST",
		path: "/work/:id/complete",
		access: ["work"],
		tool: "complete_work",
		guide: "Hands in the result of one piece of work: its claim, and the fields that how.result names for its kind. An error says what to fix; then send it again",
		takes: ["claim"],
		alsoTakes: Object.assign({}, ...Object.values(KINDS).map((kind) => kind.fields)),
		handle: async (c) => {
			const kind = await kindOf(c.env, idOf(c));
			const { body, runId } = await readWrite(c, Object.keys(kind.fields));
			return c.json(await completeWork(c.env, agentOf(c), idOf(c), body, runId));
		},
	},
	{
		method: "POST",
		path: "/work/:id/release",
		access: ["work"],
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
		access: ["search"],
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
		access: ["search"],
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
