// A job that somebody kept on their phone before they had a server, with everything on it (docs/jobs/API.md "Jobs from the
// phone"). The phone lets go of it once this answers, so nothing of it may be lost, and sent again it is there once.
import { commitChange, record } from "../activity";
import type { Owner } from "../caller";
import { companyKey } from "../companies";
import { Conflict, insert, mustChange } from "../db";
import { now, type AppEnv } from "../lib";
import type { Fields } from "../target";
import { date, list, moment, object, oneOf, requiredText, text, url, uuid } from "../validation";
import { startWork } from "../work/lifecycle";
import { storeFacts, urlKey } from "./facts";
import { jobName } from "./known";
import { readPerson, type Person } from "./people";

/** The statuses of the phone's own tracker. */
const KEPT = ["found", "submitted", "interview", "offer", "rejected", "closed"] as const;

const DAYS = ["postedOn", "deadline"] as const;
const TEXTS = { title: 300, company: 200, location: 300, salary: 500, language: 200, visa: 1000, posting: 100_000 } as const;

export const MOVE_FIELDS = ["id", ...Object.keys(TEXTS), ...DAYS, "url", "status", "statusReason", "createdAt", "submittedAt", "followUpAt", "contacts", "notes", "history"];

const maybe = <T>(v: unknown, what: string, read: (v: unknown, what: string) => T): T | null => (v === undefined || v === null ? null : read(v, what));

interface Words {
	id: string;
	text: string;
	at: number;
}

function readJob(body: Fields) {
	const texts = Object.fromEntries(Object.entries(TEXTS).map(([name, max]) => [name, text(body[name], name, max)])) as Record<keyof typeof TEXTS, string>;
	const createdAt = moment(body.createdAt, "createdAt");
	const notes: Words[] = list(body.notes ?? [], "notes", 1000, (v, w) => {
		const n = object(v, w, ["id", "text", "createdAt"]);
		return { id: uuid(n.id, `${w}.id`), text: requiredText(n.text, `${w}.text`, 10_000), at: moment(n.createdAt, `${w}.createdAt`) };
	});
	const people: Person[] = list(body.contacts ?? [], "contacts", 200, (v, w) => {
		const c = object(v, w, ["id", "name", "role", "link", "facts"]);
		return { id: uuid(c.id, `${w}.id`), ...readPerson(c) };
	});
	return {
		id: uuid(body.id, "id"),
		...texts,
		url: maybe(body.url, "url", url),
		postedOn: maybe(body.postedOn, "postedOn", date),
		deadline: maybe(body.deadline, "deadline", date),
		status: oneOf(body.status, "status", KEPT),
		statusReason: text(body.statusReason, "statusReason", 1000),
		createdAt,
		submittedAt: maybe(body.submittedAt, "submittedAt", moment),
		followUpAt: maybe(body.followUpAt, "followUpAt", moment),
		people,
		notes,
		history: list(body.history ?? [], "history", 5000, (v, w) => {
			const h = object(v, w, ["at", "summary"]);
			return { at: moment(h.at, `${w}.at`), summary: requiredText(h.summary, `${w}.summary`, 1000) };
		}),
	};
}

export async function moveJob(env: AppEnv, owner: Owner, body: Fields): Promise<void> {
	const job = readJob(body);
	const key = job.url ? urlKey(job.url) : null;
	const there = () => env.DB.prepare("SELECT id FROM jobs_jobs WHERE id = ? OR url_key = ? ORDER BY id = ? DESC").bind(job.id, key, job.id).first<string>("id");
	const found = await there();
	if (found === job.id) return;
	try {
		await (found ? join(env, owner, found, job) : add(env, owner, key, job));
	} catch (err) {
		// The same job sent twice at once: the other one was faster.
		if (!(err instanceof Conflict) || (await there()) !== job.id) throw err;
	}
}

type Moved = ReturnType<typeof readJob>;

/** What was written about it. Nobody is to answer that: it was said before there was a server. */
const addNotes = (env: AppEnv, owner: Owner, jobId: string, words: Words[], at: number): D1PreparedStatement =>
	env.DB.prepare(
		`INSERT INTO jobs_notes (id, job_id, text, added_by, hash, heard_at, created_at, updated_at)
		 SELECT value ->> '$.id', ?, value ->> '$.text', ?, '', ?, value ->> '$.at', value ->> '$.at' FROM json_each(?) WHERE 1 ON CONFLICT DO NOTHING`,
	).bind(jobId, owner.name, at, JSON.stringify(words));

const addPeople = (env: AppEnv, jobId: string, people: Person[], at: number): D1PreparedStatement =>
	env.DB.prepare(
		`INSERT INTO jobs_people (id, job_id, name, role, link, facts, created_at, updated_at)
		 SELECT value ->> '$.id', ?, value ->> '$.name', value ->> '$.role', value ->> '$.link', value ->> '$.facts', ?, ? FROM json_each(?) WHERE 1 ORDER BY key ON CONFLICT DO NOTHING`,
	).bind(jobId, at, at, JSON.stringify(people));

const history = (env: AppEnv, owner: Owner, id: string, job: Moved, last: string, at: number) =>
	record(
		env,
		owner,
		[...job.history, { at, summary: last }].map((h) => ({ action: "job.move", targetType: "job", targetId: id, jobId: id, ...h })),
	);

async function add(env: AppEnv, owner: Owner, key: string | null, job: Moved): Promise<void> {
	const stored = await storeFacts(env, { company: job.company, posting: job.posting });
	const companyId = job.company ? await env.DB.prepare("SELECT id FROM jobs_companies WHERE name_key = ?").bind(companyKey(job.company)).first<string>("id") : null;
	const at = now();
	await commitChange(env, owner, [
		insert(env, "jobs_jobs", {
			id: job.id,
			url: job.url,
			url_key: key,
			company_id: companyId,
			title: job.title,
			location: job.location,
			source: "",
			posting_hash: stored.posting || null,
			posted_on: job.postedOn,
			salary: job.salary,
			language: job.language,
			visa: job.visa,
			deadline: job.deadline,
			status: job.status,
			status_reason: job.statusReason,
			found_by: owner.name,
			created_at: job.createdAt,
			updated_at: at,
			submitted_at: job.submittedAt,
			follow_up_at: job.followUpAt,
		}),
		mustChange(env),
		addNotes(env, owner, job.id, job.notes, at),
		addPeople(env, job.id, job.people, at),
		...startWork(env, JSON.stringify([job.id]), at),
		history(env, owner, job.id, job, `Moved ${jobName(job)} from the phone`, at),
	]);
}

/** The server has this job already, by its address. It stays as it is; what the phone knew besides is written down on it. */
async function join(env: AppEnv, owner: Owner, id: string, job: Moved): Promise<void> {
	// The note with the phone's id of the job says that it came before.
	if (await env.DB.prepare("SELECT 1 FROM jobs_notes WHERE id = ?").bind(job.id).first()) return;
	const day = (ms: number | null) => ms && new Date(ms).toISOString().slice(0, 10);
	const lines: [string, string | number | null][] = [
		["Title", job.title],
		["Company", job.company],
		["Location", job.location],
		["Pay", job.salary],
		["Apply until", job.deadline],
		["Status", job.status === "found" ? "saved" : job.status],
		["Why", job.statusReason],
		["Applied on", day(job.submittedAt)],
		["Follow up on", day(job.followUpAt)],
	];
	const said = `This job was on the phone too:\n${lines.filter(([, v]) => v).map(([name, v]) => `${name}: ${v}`).join("\n")}`;
	const at = now();
	await commitChange(env, owner, [addNotes(env, owner, id, [{ id: job.id, text: said, at }, ...job.notes], at), addPeople(env, id, job.people, at), history(env, owner, id, job, "Added what the phone had about it", at)]);
}
