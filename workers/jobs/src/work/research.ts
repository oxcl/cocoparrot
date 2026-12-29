// Research: one piece for a company, whatever number of its jobs wait for it. It is used for 30 days.
import { RESEARCH_TEXTS } from "../companies";
import { insert, must, mustChange } from "../db";
import { SELECT_JOB, type JobRow } from "../jobs/facts";
import { apply, plan, recordMoves } from "../jobs/status";
import { HttpError, newId, type AppEnv } from "../lib";
import { getProfile } from "../profile/overview";
import { list, object, requiredText, text, url } from "../validation";
import type { Kind } from "./kind";
import { RESEARCH_DAYS } from "./lifecycle";
import { jobForWork } from "./payload";
import { record } from "../activity";

const CONTACTS = { min: 2, max: 3 };

/** The jobs that wait for this research. */
const waiting = async (env: AppEnv, companyId: string): Promise<JobRow[]> =>
	(await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.company_id = ? AND jobs_jobs.status = 'shortlisted' ORDER BY jobs_jobs.created_at, jobs_jobs.id`).bind(companyId).all<JobRow>()).results;

function readContacts(v: unknown, note: string) {
	const contacts = list(v, "contacts", CONTACTS.max, (item, what) => {
		const c = object(item, what, ["name", "role", "link", "facts", "matching"]);
		return {
			name: requiredText(c.name, `${what}.name`, 200),
			role: requiredText(c.role, `${what}.role`, 200),
			link: url(c.link, `${what}.link`),
			facts: requiredText(c.facts, `${what}.facts`, 3000),
			matching: requiredText(c.matching, `${what}.matching`, 3000),
		};
	});
	if (contacts.length < CONTACTS.min && !note) {
		throw new HttpError(400, `contacts has ${contacts.length}, but ${CONTACTS.min} to ${CONTACTS.max} are needed. If there really are no more, say in contactsNote where you looked and why`);
	}
	return contacts;
}

export const research: Kind = {
	about: `Find out about a company whose jobs fit. All of its jobs share the result, for ${RESEARCH_DAYS} days.`,
	gives: "in each piece company { id, name } and jobs (those waiting, with posting and notes); for all of them profile",
	fields: {
		product: "what the company makes and for whom",
		stack: "the technology it uses",
		news: "what happened there lately, with dates",
		funding: "who pays for it: funding, owners, size",
		blog: "its engineering blog, and what is worth knowing from it",
		github: "its public code, and what is worth knowing from it",
		contacts: `list of ${CONTACTS.min} to ${CONTACTS.max} people to write to about these jobs: { name, role, link (a web address that shows who they are), facts (what is known about their work), matching (what in the owner's profile fits this person) }`,
		contactsNote: `why there are fewer than ${CONTACTS.min} contacts; only then needed`,
	},
	example: {
		product: "Maps for cyclists, sold to cities",
		stack: "Kotlin, Postgres, Kubernetes (from the postings)",
		news: "Opened an office in Leipzig in May 2026",
		funding: "unknown",
		blog: "https://example.com/blog: writes about offline maps",
		github: "unknown",
		contacts: [
			{ name: "A. Example", role: "Engineering lead", link: "https://example.com/team/a", facts: "Gave a talk about offline maps", matching: "The offline cache in the maps project" },
			{ name: "B. Example", role: "Recruiter", link: "https://example.com/team/b", facts: "Named in the posting", matching: "Asks for shipped apps; there are two" },
		],
	},
	rules: [
		`${RESEARCH_TEXTS.join(", ")} are each a text, or the word unknown when you can't find it out. Never guess.`,
		"Name where a fact is from. Only public information about people, and only about their work.",
	],

	shared: async (env, agent) => ({ profile: await getProfile(env, agent) }),

	async payload(env, _agent, work) {
		const jobs = await Promise.all((await waiting(env, work.company_id!)).map((r) => jobForWork(env, r)));
		return { company: { id: work.company_id, name: work.company }, jobs };
	},

	async complete(env, agent, work, body, runId, at) {
		const texts = Object.fromEntries(
			RESEARCH_TEXTS.map((name) => {
				if (!text(body[name], name, 10_000)) throw new HttpError(400, `${name} is missing. If you can't find it out, send "unknown"`);
				return [name, text(body[name], name, 10_000)];
			}),
		);
		const contactsNote = text(body.contactsNote, "contactsNote", 2000);
		const contacts = readContacts(body.contacts, contactsNote);
		const company = work.company_id!;
		const jobs = await waiting(env, company);
		const moves = await plan(env, agent, jobs, "preparing", {}, at);
		return {
			result: { company: { id: company, name: work.company }, jobs: moves.map((m) => ({ id: m.id, status: m.to.status })) },
			statements: [
				// A job shortlisted in between waits for this research too.
				must(env, "(SELECT COUNT(*) FROM jobs_jobs WHERE company_id = ? AND status = 'shortlisted') = ?", company, moves.length),
				env.DB.prepare("UPDATE jobs_companies SET research = ?, researched_at = ?, researched_by = ? WHERE id = ?").bind(JSON.stringify({ ...texts, contactsNote }), at, agent.name, company),
				mustChange(env),
				env.DB.prepare("UPDATE jobs_contacts SET current = 0 WHERE company_id = ?").bind(company),
				...contacts.map((c) => insert(env, "jobs_contacts", { id: newId(), company_id: company, ...c })),
				record(env, agent, { action: "company.research", targetType: "company", targetId: company, runId, summary: `Researched ${work.company}` }, at),
				...(moves.length ? [...apply(env, agent, moves, at), recordMoves(env, agent, moves, runId, at)] : []),
			],
		};
	},
};
