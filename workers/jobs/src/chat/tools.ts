// What Coco can look up and do while it talks with the owner (chat.ts). Everything it does goes through the same functions as a
// change by the owner, so the same rules hold and it can be undone. What only the owner can do has no tool here.
import type { AgentTool } from "@coco/ai-sdk";
import { commitChange, record } from "../activity";
import { COCO, type Owner } from "../caller";
import { edit } from "../change";
import { rowsFor } from "../db";
import { updateJob, setPriority } from "../jobs/edit";
import { FACTS, jobRow } from "../jobs/facts";
import { jobName } from "../jobs/known";
import { addNote, justKeep } from "../jobs/notes";
import { rowsOf, setStatus, STATUSES } from "../jobs/status";
import { FILTERS, getJob, listJobs, type JobSummary } from "../jobs/view";
import { HttpError, now, type AppEnv } from "../lib";
import { addMaterial } from "../profile/material";
import { getProfile } from "../profile/overview";
import { getSearch } from "../search";
import { addSearch, SEARCH_FIELDS, updateSearch } from "../searches";
import { getSettings, settingsTarget } from "../settings";
import { act, type ActionName } from "../today/actions";
import { undo } from "../undo";
import { date, list, oneOf, requiredText, text, texts, uuid } from "../validation";
import { rewriteApplications } from "../work/lifecycle";

type Args = Record<string, unknown>;

/** A tool, and what the owner reads while it runs. */
export type ChatTool = AgentTool<Args> & { doing: string };

const string = { type: "string" };
const strings = { type: "array", items: string };
const JOBS = { ...strings, description: "Ids of the jobs" };

function tool(name: string, doing: string, description: string, properties: Record<string, object>, required: string[], run: (args: Args) => Promise<unknown>): ChatTool {
	return {
		name,
		doing,
		description,
		parameters: { type: "object", properties, required },
		parse: (args) => (required.every((r) => args[r] !== undefined && args[r] !== null && args[r] !== "") ? { ok: true, value: args } : { ok: false, error: `needs ${required.join(", ")}` }),
		async run(args) {
			try {
				return JSON.stringify(await run(args));
			} catch (err) {
				if (err instanceof HttpError) return `Not done: ${err.message}`;
				throw err;
			}
		},
	};
}

const readIds = (v: unknown, what = "jobs") => {
	const ids = [...new Set(list(v, what, 100, uuid))];
	if (!ids.length) throw new HttpError(400, `${what} is empty`);
	return ids;
};

/** Noon of that day, UTC: the same day wherever the owner is. */
const noon = (v: unknown, what: string) => Date.parse(`${date(v, what)}T12:00:00Z`);

/** What can be done with something on Today by a word of the owner's. The lines of a CV need their own words, in Today. */
const ON_TODAY = ["answer", "dismiss", "done", "later", "accept", "drop", "retry", "decline"] as const satisfies readonly ActionName[];

/** Does each, and says of every one that couldn't be done why. */
async function each(ids: readonly string[], what: (id: string) => Promise<string | void>) {
	const said: Record<string, string> = {};
	for (const id of ids) {
		try {
			said[id] = (await what(id)) ?? "done";
		} catch (err) {
			if (!(err instanceof HttpError)) throw err;
			said[id] = `Not done: ${err.message}`;
		}
	}
	return said;
}

const PAGES = 4;
/** What is shown of a posting around a word. */
const AROUND = 100;
/** How many places of one posting. */
const PLACES = 4;

/** Many jobs with what tells them apart, and where their postings say one of the words. */
async function findJobs(env: AppEnv, query: { filter?: string; q?: string; cursor?: string }, saying: readonly string[]) {
	const found: JobSummary[] = [];
	let page = await listJobs(env, query);
	found.push(...page.jobs);
	for (let n = 1; n < PAGES && page.next; n++) {
		page = await listJobs(env, { ...query, cursor: page.next });
		found.push(...page.jobs);
	}
	const more = await rowsFor<{ id: string; language: string; visa: string; text: string | null }>(
		env,
		`SELECT jobs_jobs.id, jobs_jobs.language, jobs_jobs.visa, ${saying.length ? "jobs_postings.text" : "NULL AS text"} FROM jobs_jobs LEFT JOIN jobs_postings ON jobs_postings.hash = jobs_jobs.posting_hash WHERE jobs_jobs.id IN (SELECT value FROM json_each(?))`,
		found.map((j) => j.id),
	);
	const about = new Map(more.map((m) => [m.id, m]));
	// Whole words, so that Germany isn't German.
	const words = saying.length ? new RegExp(`(?<![\\p{L}\\p{N}])(?:${saying.map((w) => w.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|")})(?![\\p{L}\\p{N}])`, "giu") : null;
	const says = (text: string | null) => {
		const places: string[] = [];
		let end = -1;
		for (const { index, 0: word } of words ? (text ?? "").matchAll(words) : []) {
			if (index < end) continue; // shown already
			end = index + word.length + AROUND;
			places.push(text!.slice(Math.max(0, index - AROUND), end).replace(/\s+/g, " "));
			if (places.length === PLACES) break;
		}
		return places;
	};
	return {
		jobs: found.flatMap((j) => {
			const { language, visa, text } = about.get(j.id)!;
			const where = says(text);
			if (saying.length && !where.length) return [];
			const { id, title, company, location, salary, status, statusReason, priority, verdictLine, submittedAt } = j;
			const all = { id, title, company, location, salary, language, visa, status, statusReason, priority, verdict: verdictLine, sent: submittedAt && new Date(submittedAt).toISOString().slice(0, 10), says: where };
			return [Object.fromEntries(Object.entries(all).filter(([, v]) => v && !(Array.isArray(v) && !v.length)))];
		}),
		looked: found.length,
		next: page.next,
		counts: page.counts,
	};
}

async function writeAnew(env: AppEnv, me: Owner, id: string, what: string): Promise<string> {
	const job = await jobRow(env, id);
	const written = await env.DB.prepare("SELECT 1 FROM jobs_cvs WHERE job_id = ?").bind(id).first();
	if (!["found", "shortlisted", "preparing", "ready"].includes(job.status)) throw new HttpError(409, `${jobName(job)} is ${job.status}: nothing is written for it any more`);
	const { value } = await addNote(env, me, id, { text: `You asked: ${what}` }, null);
	await justKeep(env, value.id);
	if (!written) return "Its application isn't written yet. This is kept with the job and is followed when it is. To have it written soon, set its priority to 5";
	const at = now();
	await commitChange(env, me, [
		...rewriteApplications(env, JSON.stringify([id]), at),
		record(env, me, { action: "work.again", targetType: "work", targetId: id, jobId: id, summary: `Has the application for ${jobName(job)} written anew` }, at),
	]);
	return "It is being written anew, which takes some minutes";
}

export const chatTools = (env: AppEnv, me: Owner): ChatTool[] => [
	tool(
		"find_jobs",
		"Looking through your jobs",
		`The owner's jobs, up to ${PAGES * 50} at once. filter: ${Object.keys(FILTERS).join(", ")}. collected: not written yet; running: an application is written or was sent; active (when left out): all that can still be applied to, highest priority first. q: words that are all in title, company or place. saying: words to look for in the postings, in every language they may be written in (["German", "Deutsch"]): only jobs whose posting has one of them, with the place where it says so. That is how to find what many jobs have in common; read_job is for a few. cursor: the next of the answer before`,
		{ filter: string, q: string, saying: strings, cursor: string },
		[],
		({ filter, q, saying, cursor }) => findJobs(env, { filter: filter ? String(filter) : undefined, q: q ? String(q) : undefined, cursor: cursor ? String(cursor) : undefined }, texts(saying ?? [], "saying", 10, 60)),
	),
	tool("read_job", "Reading about a job", "Everything about one job: the posting, the verdict, what was found out about the company, its CV, letter, answers and notes", { job: string }, ["job"], async ({ job }) =>
		getJob(env, COCO, await jobRow(env, uuid(job, "job"))),
	),
	tool("read_profile", "Reading your profile", "All that is known about the owner: basics, jobs, projects, education with the facts and lines of each", {}, [], () => getProfile(env, COCO)),
	tool("read_search", "Looking at your searches", "What new jobs are looked for: the searches, and the lists that hold for all of them", {}, [], () => getSearch(env)),

	tool(
		"change_jobs",
		"Changing your jobs",
		`Sets the status or the priority of up to 100 jobs. status: ${STATUSES.filter((s) => s !== "ready").join(", ")}. skipped: the owner doesn't want it; found: brings one back; submitted: only when the owner says that they have applied themselves, with sentOn if it wasn't today; interview, offer, rejected: when the owner tells you that news; closed: it can't be applied to any more. reason: why, in a few words. priority, of jobs that weren't sent: 5 is first, 1 last; 4 or 5 has the application written within the hour or so, which is all there is to do when the owner wants one written; the others are written when the owner has few left to go through`,
		{ jobs: JOBS, status: string, reason: string, sentOn: { ...string, description: "2026-09-30" }, priority: { type: "integer" } },
		["jobs"],
		async ({ jobs, status, reason, sentOn, priority }) => {
			const ids = readIds(jobs);
			if (!status && !priority) throw new HttpError(400, "Give a status or a priority");
			return {
				...(status ? {
					changed: await setStatus(env, me, ids, oneOf(status, "status", STATUSES), text(reason ?? "", "reason", 1000), null, sentOn ? { sentAt: Math.min(noon(sentOn, "sentOn"), now()) } : {}),
				} : {}),
				...(priority ? { priority: await each(ids, async (id) => void (await setPriority(env, me, id, Number(priority), null))) } : {}),
			};
		},
	),
	tool(
		"write_anew",
		"Having it written anew",
		"Has the CV, cover letter and answers that are written for these jobs written anew, when the owner wants something different on them. For a job without them it only keeps the wish. what: their wish, complete and clear on its own, because whoever writes reads nothing else of this talk",
		{ jobs: JOBS, what: string },
		["jobs", "what"],
		({ jobs, what }) => each(readIds(jobs), (id) => writeAnew(env, me, id, requiredText(what, "what", 2000))),
	),
	tool(
		"change_job",
		"Changing a job",
		"Changes facts of a job, only those given. Dates are like 2026-09-30, or null. followUpOn: the day to be reminded to follow up on an application that was sent, null for never",
		{ job: string, ...Object.fromEntries(FACTS.filter((f) => f !== "form").map((f) => [f, string])), followUpOn: string },
		["job"],
		async ({ job, form: _, followUpOn, ...facts }) => {
			const days = followUpOn === undefined ? {} : { followUpAt: followUpOn === null ? null : noon(followUpOn, "followUpOn") };
			await updateJob(env, me, uuid(job, "job"), { ...Object.fromEntries(Object.entries(facts).filter(([name]) => (FACTS as string[]).includes(name))), ...days }, null);
			return "done";
		},
	),
	tool("add_note", "Writing a note", "Keeps something with a job that the owner wants to remember", { job: string, text: string }, ["job", "text"], async ({ job, text: words }) => {
		const { value } = await addNote(env, me, uuid(job, "job"), { text: words }, null);
		await justKeep(env, value.id);
		return "done";
	}),
	tool(
		"on_today",
		"Going through Today",
		"Does things that wait on Today, by their ids in today. action: answer (a question, with text: what the owner told you, in their words, nothing added), dismiss (a question, message or follow-up that isn't needed), done (they did it), later (follow up in another week), accept or drop (a drafted answer), retry (work that failed), decline (an offer). Each kind of thing takes only the actions that fit it",
		{ items: { ...strings, description: "Ids from today" }, action: string, text: string },
		["items", "action"],
		async ({ items, action, text: words }) => {
			const name = oneOf(action, "action", ON_TODAY);
			const ids = list(items, "items", 100, (v, what) => requiredText(v, what, 200));
			return each(ids, async (id) => void (await act(env, me, id, name, name === "answer" ? { text: requiredText(words, "text", 10_000) } : {})));
		},
	),
	tool(
		"change_rules",
		"Keeping what you want",
		"Changes what the owner wants for every application or every job from now on. add: one sentence that is clear on its own, in their sense and with nothing added (“On CVs for jobs in Germany, put my photo.”), unless rules says it already. remove: a line that doesn't hold any more, whole, as it is in rules. Both together replace one",
		{ add: string, remove: string },
		[],
		async ({ add, remove }) => {
			const [line, old] = [add, remove].map((v, i) => text(v ?? "", i ? "remove" : "add", 20_000).trim().replace(/\s+/g, " "));
			if (!line && !old) throw new HttpError(400, "Give add or remove");
			const { guideText } = await getSettings(env);
			const rules = guideText.split("\n").filter((r, i) => r || i);
			const flat = (r: string) => r.trim().replace(/\s+/g, " ");
			if (old && !rules.some((r) => flat(r) === old)) throw new HttpError(404, "There is no such line in rules");
			const left = rules.filter((r) => !old || flat(r) !== old);
			const to = text([...left, ...(line && !left.includes(line) ? [line] : [])].join("\n"), "rules", 20_000);
			const summary = line ? `Kept a rule of yours: ${line}` : `Took back a rule of yours: ${old}`;
			await edit(env, me, settingsTarget, "1", { guideText }, { guideText: to }, { summary: summary.slice(0, 500) });
			return { rules: to };
		},
	),
	tool(
		"keep_fact",
		"Keeping it in your profile",
		"Keeps something new about the owner that a CV could use, in their words. entry: the id of the entry in profile it is about; left out when it is about them in general",
		{ text: string, entry: string },
		["text"],
		async ({ text: words, entry }) => {
			await addMaterial(env, me, { text: words, entryId: entry ? uuid(entry, "entry") : null }, null);
			return "done";
		},
	),
	tool(
		"save_search",
		"Changing your searches",
		"Adds what is looked for, or changes one with its id; only the fields that are given change. title: its name. kinds (of work), countries, languages: lists, empty for any. workplace: any, remote or on_site. sponsor: the employer must sponsor a visa. note: anything else. enabled: false switches it off. Look at read_search first",
		{ id: string, title: string, kinds: strings, countries: strings, languages: strings, workplace: string, sponsor: { type: "boolean" }, note: string, enabled: { type: "boolean" } },
		[],
		async ({ id, ...fields }) => {
			const known = Object.fromEntries(Object.entries(fields).filter(([name]) => (SEARCH_FIELDS as readonly string[]).includes(name)));
			return id ? updateSearch(env, me, uuid(id, "id"), known, null) : (await addSearch(env, me, known, null)).value;
		},
	),
	tool("undo", "Taking it back", "Takes back something you did, by its id in did", { ids: { type: "array", items: { type: "integer" } } }, ["ids"], ({ ids }) =>
		// The latest first: each finds the fields as its change left them.
		each(list(ids, "ids", 100, (v) => String(Number(v))).sort((a, b) => Number(b) - Number(a)), async (id) => void (await undo(env, me, Number(id)))),
	),
];
