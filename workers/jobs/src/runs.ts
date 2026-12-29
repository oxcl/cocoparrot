// Runs: one round of an agent's work, opened and closed by it. Writes name the run they belong to, so the owner sees what
// came out of it. docs/jobs/API.md "Runs".
import { commitChange, record } from "./activity";
import { isOwner, type Agent, type Caller } from "./caller";
import { once } from "./change";
import { insert, mustChange } from "./db";
import { HttpError, newId, now, type AppEnv } from "./lib";
import type { Fields } from "./target";
import { list, number, object, oneLine, requiredText, text, url, uuid } from "./validation";

interface Skipped {
	title: string;
	company: string;
	url?: string;
	reason: string;
}

/** What closing it says. */
interface Summary {
	looked: number;
	found: number;
	skipped: Skipped[];
	problems: string;
}

/** While it is open the fields of its summary are null. */
export type Run = { id: string; agent: string; key: string; purpose: string; openedAt: number; closedAt: number | null } & (Summary | Record<keyof Summary, null>);

interface RunRow {
	id: string;
	agent: string;
	key: string;
	purpose: string;
	opened_at: number;
	closed_at: number | null;
	summary: string | null;
}
const SELECT = "SELECT jobs_runs.id, jobs_agents.name AS agent, jobs_runs.key, jobs_runs.purpose, jobs_runs.opened_at, jobs_runs.closed_at, jobs_runs.summary FROM jobs_runs JOIN jobs_agents ON jobs_agents.id = jobs_runs.agent_id";

const toRun = (r: RunRow): Run => ({
	id: r.id,
	agent: r.agent,
	key: r.key,
	purpose: r.purpose,
	openedAt: r.opened_at,
	closedAt: r.closed_at,
	...(r.summary ? (JSON.parse(r.summary) as Summary) : { looked: null, found: null, skipped: null, problems: null }),
});

/** The `runId` a write says it belongs to: the agent's own open run, or none. */
export async function runOf(env: AppEnv, caller: Caller, runId: unknown): Promise<string | null> {
	if (runId === undefined || runId === null) return null;
	if (isOwner(caller)) throw new HttpError(400, "runId is only for agents");
	const id = uuid(runId, "runId");
	const open = await env.DB.prepare("SELECT 1 FROM jobs_runs WHERE id = ? AND agent_id = ? AND closed_at IS NULL").bind(id, caller.id).first();
	if (!open) throw new HttpError(400, "runId isn't an open run of yours. Open one with POST /runs, or leave runId out");
	return id;
}

export async function getRun(env: AppEnv, id: string): Promise<Run> {
	const row = await env.DB.prepare(`${SELECT} WHERE jobs_runs.id = ?`).bind(id).first<RunRow>();
	if (!row) throw new HttpError(404, "No such run");
	return toRun(row);
}

/** Opens a run. The same key is the same run, open or closed. */
export function openRun(env: AppEnv, agent: Agent, body: Fields): Promise<{ value: Run; created: boolean }> {
	const key = oneLine(body.key, "key", 100);
	const purpose = oneLine(body.purpose, "purpose", 300);
	return once(
		async () => {
			const row = await env.DB.prepare(`${SELECT} WHERE jobs_runs.agent_id = ? AND jobs_runs.key = ?`).bind(agent.id, key).first<RunRow>();
			return row && toRun(row);
		},
		async () => {
			const [id, at] = [newId(), now()];
			await commitChange(env, agent, [
				insert(env, "jobs_runs", { id, agent_id: agent.id, key, purpose, opened_at: at }),
				mustChange(env),
				record(env, agent, { action: "run.open", kind: "run", targetType: "run", targetId: id, runId: id, summary: `Started: ${purpose}` }, at),
			]);
			return getRun(env, id);
		},
	);
}

function readSummary(body: Fields): Summary {
	const skipped = list(body.skipped, "skipped", 1000, (item, what): Skipped => {
		const s = object(item, what, ["title", "company", "url", "reason"]);
		return {
			title: requiredText(s.title, `${what}.title`, 300),
			company: requiredText(s.company, `${what}.company`, 200),
			...(s.url === undefined || s.url === null ? {} : { url: url(s.url, `${what}.url`) }),
			reason: requiredText(s.reason, `${what}.reason`, 1000),
		};
	});
	return { looked: number(body.looked, "looked", 0, 1_000_000, true), found: number(body.found, "found", 0, 1_000_000, true), skipped, problems: text(body.problems, "problems", 10_000) };
}

/** Closes the agent's own run. The same request again answers it as it is; another summary for a closed run is refused. */
export async function closeRun(env: AppEnv, agent: Agent, id: string, body: Fields): Promise<Run> {
	const summary = JSON.stringify(readSummary(body));
	const mine = () => env.DB.prepare(`${SELECT} WHERE jobs_runs.id = ? AND jobs_runs.agent_id = ?`).bind(id, agent.id).first<RunRow>();
	const row = await mine();
	if (!row) throw new HttpError(404, "No such run of yours");
	const closed = async (): Promise<Run | null> => {
		const r = (await mine())!;
		if (r.closed_at === null) return null;
		if (r.summary !== summary) throw new HttpError(409, "This run is closed already, with another summary. Open a new run with a new key");
		return toRun(r);
	};
	const { looked, found, skipped, problems } = JSON.parse(summary) as Summary;
	const { value } = await once(closed, async () => {
		const at = now();
		await commitChange(env, agent, [
			env.DB.prepare("UPDATE jobs_runs SET closed_at = ?, summary = ? WHERE id = ? AND closed_at IS NULL").bind(at, summary, id),
			mustChange(env),
			record(
				env,
				agent,
				{ action: "run.close", kind: "run", targetType: "run", targetId: id, runId: id, summary: `Finished: ${row.purpose}. Looked at ${looked}, found ${found}, skipped ${skipped.length}${problems ? `. Problems: ${problems}` : ""}` },
				at,
			),
		]);
		return getRun(env, id);
	});
	return value;
}
