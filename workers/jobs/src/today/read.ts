// Items as the apps show them, each with everything needed to do it.
import { isAssisted } from "../agents";
import type { Owner } from "../caller";
import type { Contact } from "../companies";
import { rowsFor } from "../db";
import { OF_ASSISTANTS, type ItemType, type Section } from "../items";
import { toSend } from "../jobs/application";
import { SELECT_JOB, type JobRow } from "../jobs/facts";
import { getMessages } from "../jobs/messages";
import type { Person } from "../jobs/people";
import { HttpError, type AppEnv } from "../lib";
import { bulletsOf } from "../profile/bullets";
import { listEntries } from "../profile/entries";
import { entryTitle } from "../profile/entry-data";
import { materialOf } from "../profile/material";
import { MAX_ATTEMPTS, OPEN } from "../work/lifecycle";
import { dueItems, type DueType } from "./due";

export interface ItemJob {
	id: string;
	title: string;
	company: string;
	url: string | null;
}

export interface Item {
	id: string;
	type: ItemType | DueType;
	section: Section;
	job: ItemJob | null;
	/** What is needed, in one line. */
	title: string;
	why: string;
	createdAt: number;
	data: Record<string, unknown>;
}

export interface ItemRow {
	id: string;
	type: ItemType;
	section: Section;
	job_id: string | null;
	ref_id: string | null;
	data: string;
	state: "open" | "done" | "cancelled";
	created_at: number;
	done_with: string | null;
}
export const ITEM_COLUMNS = "jobs_items.id, jobs_items.type, jobs_items.section, jobs_items.job_id, jobs_items.ref_id, jobs_items.data, jobs_items.state, jobs_items.created_at, jobs_items.done_with";

/** All that these items need, read once for all of them: the number of queries doesn't grow with the list. */
async function readFor(env: AppEnv, owner: Owner, items: readonly ItemRow[]) {
	const of = (type: ItemType) => items.filter((i) => i.type === type);
	const texts = (kind: string) => of("rewrite").filter((i) => JSON.parse(i.data).kind === kind).map((i) => i.ref_id!);
	const jobIds = (type: ItemType) => of(type).map((i) => i.job_id!);
	const messaging = of("message");
	const [jobs, bullets, answers, entries, sending, contacts, messages, people, assisted, drafting] = await Promise.all([
		rowsFor<JobRow>(env, `${SELECT_JOB} WHERE jobs_jobs.id IN (SELECT value FROM json_each(?))`, items.map((i) => i.job_id)),
		bulletsOf(env, texts("bullet")),
		rowsFor<{ id: string; question: string; text: string; sources: string }>(env, "SELECT id, question, text, sources FROM jobs_answers WHERE id IN (SELECT value FROM json_each(?))", texts("answer")),
		texts("bullet").length ? listEntries(env, owner) : [],
		toSend(env, jobIds("submit")),
		// Those of a message, and all of a company to follow up at.
		rowsFor<Contact & { company_id: string; current: number }>(
			env,
			`SELECT id, name, role, link, facts, matching, company_id, current FROM jobs_contacts
			 WHERE id IN (SELECT value FROM json_each(?1)) OR current = 1 AND company_id IN (SELECT company_id FROM jobs_jobs WHERE id IN (SELECT value FROM json_each(?1))) ORDER BY rowid`,
			[...messaging.map((i) => i.ref_id), ...jobIds("followup")],
		),
		getMessages(env, messaging.map((i) => i.id)),
		rowsFor<Person & { job_id: string }>(env, "SELECT id, name, role, link, facts, job_id FROM jobs_people WHERE deleted_at IS NULL AND job_id IN (SELECT value FROM json_each(?)) ORDER BY created_at, rowid", jobIds("followup")),
		messaging.length > 0 && isAssisted(env),
		rowsFor<{ job_id: string }>(env, `SELECT job_id FROM jobs_work WHERE kind = 'message' AND ${OPEN} AND status <> 'failed' AND job_id IN (SELECT value FROM json_each(?))`, jobIds("message")),
	]);
	const sources = [...bullets.flatMap((b) => b.sources), ...answers.flatMap((a): string[] => JSON.parse(a.sources)), ...[...messages.values()].flatMap((m) => m.sources)];
	const material = sources.length ? await materialOf(env, sources) : [];
	return {
		jobs,
		bullets,
		answers,
		entries,
		sending,
		contacts,
		messages,
		people,
		drafting: new Set(assisted ? drafting.map((w) => w.job_id) : []),
		materialOf: (ids: readonly string[]) => material.filter((m) => ids.includes(m.id)),
	};
}

type Known = Awaited<ReturnType<typeof readFor>>;
type Said = Pick<Item, "title" | "why" | "data">;
type Reader = (known: Known, item: ItemRow, job: JobRow, data: Record<string, any>) => Said;

/** An update has its whole message in `text`. */
const update =
	(title: string): Reader =>
	(_known, _item, _job, data) => ({ title, why: "", data });

const READ: Record<ItemType, Reader> = {
	rewrite({ answers, bullets, entries, materialOf }, item, _job, { kind }) {
		if (kind === "answer") {
			const answer = answers.find((a) => a.id === item.ref_id)!;
			return { title: `Check the answer to: ${answer.question}`, why: "An agent drafted it. Write it in your words, or accept it as it is", data: { kind, draft: answer.text, sources: materialOf(JSON.parse(answer.sources)), question: answer.question } };
		}
		const bullet = bullets.find((b) => b.id === item.ref_id);
		const of = entries.find((e) => e.id === bullet?.entryId);
		if (!bullet || !of) throw new HttpError(404, "No such bullet");
		const entry = { id: of.id, title: entryTitle(of.type, of.data) };
		return { title: `Write a line about ${entry.title} in your words`, why: "Only your own words go on a CV", data: { kind, draft: bullet.text, sources: materialOf(bullet.sources), entry } };
	},
	answer: (_known, _item, _job, { question, reason }) => ({ title: question, why: reason, data: { question, reason } }),
	submit({ sending }, _item, job) {
		const { photoMissing, ...send } = sending.get(job.id)!;
		const why = photoMissing ? "Everything is ready but your photo, which this CV should have. Add it in Profile, Basics" : null;
		if (send.mail) return { title: "Send the application by email", why: why ?? "Your email and the CV are ready. Read it, then send it from your own mail app", data: { url: job.url, ...send, deadline: job.deadline } };
		return { title: "Submit the application", why: why ?? (send.letter ? "The CV and the cover letter are ready" : "The CV is ready"), data: { url: job.url, ...send, deadline: job.deadline } };
	},
	message({ contacts, messages, materialOf, drafting }, item, job) {
		const { name, role, link, facts, matching } = contacts.find((c) => c.id === item.ref_id)!;
		const { draft, sources, reach, text } = messages.get(item.id)!;
		const why = text ? "Your message is written. Send it to them" : draft ? "You applied, and this person works there. Say the draft in your own words, then send it" : "You applied, and this person works there";
		return { title: `Write to ${name}, ${role}`, why, data: { contact: { name, role, link, facts, matching }, draft, sources: materialOf(sources), reach, words: text, drafting: !draft && !text && drafting.has(job.id) } };
	},
	followup({ people, contacts }, _item, job) {
		const own = people.filter((p) => p.job_id === job.id).map(({ job_id: _, ...p }) => ({ ...p, matching: "" }));
		const theirs = contacts.filter((c) => c.current && c.company_id === job.company_id).map(({ company_id: _, current: __, ...c }) => c);
		return { title: "Follow up on your application", why: "Ask how it stands, if you haven't heard from them", data: { submittedAt: job.submitted_at, contacts: [...own, ...theirs] } };
	},
	prepare: () => ({ title: "Prepare for the interview", why: "You are invited", data: {} }),
	reply: update("Reply"),
	rejected: update("Rejected"),
	confirmed: update("Application received"),
	interview: update("Invited to an interview"),
	quiet: update("An agent went quiet"),
	failed: (_known, _item, _job, data) => ({ title: "Work failed", why: `It was tried ${MAX_ATTEMPTS} times`, data }),
};

/** These items as the apps show them, in the same order. */
export async function readItems(env: AppEnv, owner: Owner, items: readonly ItemRow[]): Promise<Item[]> {
	const known = await readFor(env, owner, items);
	return items.map((item) => {
		const job = known.jobs.find((j) => j.id === item.job_id);
		// Only updates may be about no job, and those read none.
		if (item.job_id && !job) throw new HttpError(404, "No such job");
		return {
			id: item.id,
			type: item.type,
			section: item.section,
			job: job ? { id: job.id, title: job.title, company: job.company, url: job.url } : null,
			createdAt: item.created_at,
			...READ[item.type](known, item, job!, JSON.parse(item.data)),
		};
	});
}

/** The open items of a job, oldest first. */
export async function jobItems(env: AppEnv, owner: Owner, jobId: string): Promise<Item[]> {
	const { results } = await env.DB.prepare(`SELECT ${ITEM_COLUMNS} FROM jobs_items WHERE job_id = ? AND state = 'open' ORDER BY created_at, rowid`).bind(jobId).all<ItemRow>();
	const assisted = await isAssisted(env);
	const kept = await readItems(env, owner, results.filter((row) => assisted || !OF_ASSISTANTS.includes(row.type)));
	return [...(await dueItems(env, jobId)), ...kept];
}
