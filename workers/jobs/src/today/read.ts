// Items as the apps show them, each with everything needed to do it.
import { isAssisted } from "../agents";
import type { Owner } from "../caller";
import { getResearch, type Contact } from "../companies";
import { OF_ASSISTANTS, type ItemType, type Section } from "../items";
import { getAnswers } from "../jobs/answers";
import { detailsOf, getCv, photoMissing } from "../jobs/application";
import { jobRow, type JobRow } from "../jobs/facts";
import { getMessage } from "../jobs/messages";
import { listPeople } from "../jobs/people";
import { type AppEnv } from "../lib";
import { getBullet } from "../profile/bullets";
import { listEntries } from "../profile/entries";
import { entryTitle } from "../profile/entry-data";
import { materialOf } from "../profile/material";
import { MAX_ATTEMPTS } from "../work/lifecycle";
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
export const ITEM_COLUMNS = "items.id, items.type, items.section, items.job_id, items.ref_id, items.data, items.state, items.created_at, items.done_with";

type Said = Pick<Item, "title" | "why" | "data">;
type Reader = (env: AppEnv, owner: Owner, item: ItemRow, job: JobRow, data: Record<string, any>) => Promise<Said>;

/** An update has its whole message in `text`. */
const update =
	(title: string): Reader =>
	async (_env, _owner, _item, _job, data) => ({ title, why: "", data });

const entriesOf = async (env: AppEnv, owner: Owner) => (await listEntries(env, owner)).map((e) => ({ id: e.id, title: entryTitle(e.type, e.data) }));

export const contactOf = (env: AppEnv, id: string) => env.DB.prepare("SELECT name, role, link, facts, matching FROM contacts WHERE id = ?").bind(id).first<Omit<Contact, "id">>();

const answerText = (env: AppEnv, id: string) => env.DB.prepare("SELECT question, text, sources FROM answers WHERE id = ?").bind(id).first<{ question: string; text: string; sources: string }>();

const READ: Record<ItemType, Reader> = {
	async rewrite(env, owner, item, _job, { kind }) {
		if (kind === "answer") {
			const answer = (await answerText(env, item.ref_id!))!;
			return { title: `Check the answer to: ${answer.question}`, why: "An agent drafted it. Write it in your words, or accept it as it is", data: { kind, draft: answer.text, sources: await materialOf(env, JSON.parse(answer.sources)), question: answer.question } };
		}
		const bullet = await getBullet(env, item.ref_id!);
		const [sources, entries] = await Promise.all([materialOf(env, bullet.sources), entriesOf(env, owner)]);
		const entry = entries.find((e) => e.id === bullet.entryId);
		return { title: `Write a line about ${entry!.title} in your words`, why: "Only your own words go on a CV", data: { kind, draft: bullet.text, sources, entry } };
	},
	async answer(_env, _owner, _item, _job, { question, reason }) {
		return { title: question, why: reason, data: { question, reason } };
	},
	async submit(env, owner, _item, job) {
		const [cv, answers, noPhoto] = await Promise.all([getCv(env, owner, job), getAnswers(env, owner, job.id), photoMissing(env, job.id)]);
		const details = await detailsOf(env, cv?.email ?? "");
		return { title: "Submit the application", why: noPhoto ? "Everything is ready but your photo, which this CV should have. Add it in Profile, Basics" : cv?.letter ? "The CV and the cover letter are ready" : "The CV is ready", data: { url: job.url, details, pdf: cv?.pdf ?? null, letter: cv?.letter ?? "", answers: answers.map(({ question, text }) => ({ question, text })), deadline: job.deadline } };
	},
	async message(env, _owner, item) {
		const [contact, { draft, sources, reach, text }] = await Promise.all([contactOf(env, item.ref_id!), getMessage(env, item.id)]);
		const drafting = !draft && !text && (await isAssisted(env)) && !!(await env.DB.prepare("SELECT 1 FROM work WHERE kind = 'message' AND job_id = ? AND status IN ('waiting', 'claimed')").bind(item.job_id).first());
		const why = text ? "Your message is written. Send it to them" : draft ? "You applied, and this person works there. Say the draft in your own words, then send it" : "You applied, and this person works there";
		return { title: `Write to ${contact!.name}, ${contact!.role}`, why, data: { contact, draft, sources: await materialOf(env, sources), reach, words: text, drafting } };
	},
	async followup(env, _owner, _item, job) {
		const [own, { contacts }] = await Promise.all([listPeople(env, job.id), getResearch(env, job.company_id)]);
		return { title: "Follow up on your application", why: "Ask how it stands, if you haven't heard from them", data: { submittedAt: job.submitted_at, contacts: [...own.map((p) => ({ ...p, matching: "" })), ...contacts] } };
	},
	prepare: async () => ({ title: "Prepare for the interview", why: "You are invited", data: {} }),
	reply: update("Reply"),
	rejected: update("Rejected"),
	confirmed: update("Application received"),
	interview: update("Invited to an interview"),
	quiet: update("An agent went quiet"),
	failed: async (_env, _owner, _item, _job, data) => ({ title: "Work failed", why: `It was tried ${MAX_ATTEMPTS} times`, data }),
};

export async function readItem(env: AppEnv, owner: Owner, item: ItemRow): Promise<Item> {
	// Only updates may be about no job, and those read none.
	const job = item.job_id ? await jobRow(env, item.job_id) : null;
	return {
		id: item.id,
		type: item.type,
		section: item.section,
		job: job && { id: job.id, title: job.title, company: job.company, url: job.url },
		createdAt: item.created_at,
		...(await READ[item.type](env, owner, item, job!, JSON.parse(item.data))),
	};
}

/** The open items of a job, oldest first. */
export async function jobItems(env: AppEnv, owner: Owner, jobId: string): Promise<Item[]> {
	const { results } = await env.DB.prepare(`SELECT ${ITEM_COLUMNS} FROM items WHERE job_id = ? AND state = 'open' ORDER BY created_at, rowid`).bind(jobId).all<ItemRow>();
	const assisted = await isAssisted(env);
	const kept = Promise.all(results.filter((row) => assisted || !OF_ASSISTANTS.includes(row.type)).map((row) => readItem(env, owner, row)));
	return [...(await dueItems(env, jobId)), ...(await kept)];
}
