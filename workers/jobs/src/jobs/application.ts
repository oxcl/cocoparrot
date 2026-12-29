// What is sent for a job: the CV (a stored selection of the profile and the file made of it) and the answers to the
// form's questions. docs/jobs/API.md "Writing rules".
import { must, rowsFor } from "../db";
import { isOwner, type Caller } from "../caller";
import { fieldFor, formOf, questionsIn, type FormField } from "./form";
import { emailOf, website } from "../cv/names";
import { FILE_FRESH, makeFile, UNFINISHED } from "../cv/file";
import { skillsOf, type Section } from "../cv/selection";
import { selectionOf, SELECTION_COLUMNS, type SelectionRow } from "../cv/stored";
import { disposition, HttpError, type AppEnv } from "../lib";
import { getBasics, type Intro, type SkillGroup } from "../profile/basics";
import { listBullets, type Bullet } from "../profile/bullets";
import { listEntries } from "../profile/entries";
import { entryTitle } from "../profile/entry-data";
import { allThere } from "./answers";
import type { JobRow } from "./facts";
import { jobName } from "./known";
import { OPEN } from "../work/lifecycle";

export interface Cv {
	/** The name of this application (cv/names.ts), like "jh-desk". */
	alias: string;
	/** The address it shows. */
	email: string;
	/** Where it leads on the owner's website; "" when they have none. */
	website: string;
	headline: string;
	intro: Intro | null;
	sections: Section[];
	/** `coursework`: what of it was chosen; left out when all of it is. */
	entries: { id: string; heading: string; bullets: Bullet[]; coursework?: string[] }[];
	skillGroups: SkillGroup[];
	/** Whether it is made with the owner's photo: `missing` when it should be and there is none yet. */
	photo: "no" | "yes" | "missing";
	/** The cover letter, for the owner with their name under it; "" when there is none, or one the caller may not see. */
	letter: string;
	mail: Mail | null;
	/** Null while there is none that is up to date. */
	pdf: { hash: string; size: number } | null;
	/** Why there is none, when there will be. */
	pdfLater: Later | null;
}

/** An application that goes out as a mail, whose text is the letter. */
export interface Mail {
	/** "" when nobody found the address. */
	to: string;
	subject: string;
}
const mailOf = (stored: string | null): Mail | null => (stored ? JSON.parse(stored) : null);

/** A file that isn't there yet. `soon`: it comes by itself, so it is worth looking again in some seconds. */
export interface Later {
	soon: boolean;
	says: string;
}

/** A cover letter as it is sent. */
export const signed = (letter: string, name: string): string => `${letter}\n${name}`.trim();

/** Why the CV of this job, which isn't sent, has no file that is up to date. */
async function whyLater(env: AppEnv, jobId: string): Promise<Later> {
	const row = (await env.DB.prepare(`SELECT pdf_problem AS problem, ${unfinished("?1")} AS open, (SELECT status FROM jobs_work WHERE job_id = jobs_cvs.job_id AND kind = 'write' AND ${OPEN}) AS writing FROM jobs_cvs WHERE job_id = ?1`).bind(jobId).first<{ problem: string; open: number; writing: string | null }>())!;
	if (row.writing === "failed") return { soon: false, says: "Writing this application anew failed. You can start it again in Today, under what happened." };
	if (row.writing) return { soon: true, says: "This application is being written anew right now. The PDF is here again when that is done, usually in a few minutes." };
	if (row.open) return { soon: false, says: "Something in this application still waits for you in Today. The PDF is made as soon as that is done." };
	if (row.problem && row.problem !== UNFINISHED) return { soon: false, says: `The PDF can't be made. ${row.problem}` };
	return row.problem ? { soon: false, says: row.problem } : { soon: true, says: "The PDF is being made. That takes a few seconds." };
}

/** The CV as the caller may see it. Until it is sent, an entry that isn't for CVs any more isn't on it. */
export async function getCv(env: AppEnv, caller: Caller, job: JobRow): Promise<Cv | null> {
	const row = await env.DB.prepare(`SELECT ${SELECTION_COLUMNS}, CASE WHEN ? OR ${FILE_FRESH} THEN pdf_hash END AS hash, pdf_size, (SELECT name FROM jobs_names WHERE job_id = jobs_cvs.job_id) AS alias, ${emailOf("jobs_names.job_id = jobs_cvs.job_id")} AS email, CASE WHEN ? OR ${allThere("jobs_cvs.letter_sources")} THEN letter ELSE '' END AS letter, mail FROM jobs_cvs WHERE job_id = ?`)
		.bind(job.submitted_at === null ? 0 : 1, isOwner(caller) ? 1 : 0, job.id)
		.first<SelectionRow & { hash: string | null; pdf_size: number | null; alias: string; email: string; letter: string; mail: string | null }>();
	if (!row) return null;
	const [site, basics, entries, bullets, pdfLater] = await Promise.all([website(env), getBasics(env), listEntries(env, caller), listBullets(env), row.hash || job.submitted_at !== null || !isOwner(caller) ? null : whyLater(env, job.id)]);
	const selection = selectionOf(row);
	return {
		alias: row.alias,
		email: row.email,
		website: site(`/${row.alias}`),
		headline: selection.headline,
		intro: basics.intros.find((i) => i.id === row.intro_id) ?? null,
		sections: selection.sections,
		photo: !selection.photo ? "no" : basics.photo ? "yes" : "missing",
		skillGroups: skillsOf(selection.skillGroups, basics.skillGroups),
		letter: isOwner(caller) && row.letter ? signed(row.letter, basics.name) : row.letter,
		mail: mailOf(row.mail),
		entries: selection.entries.flatMap((s) => {
			const entry = entries.find((e) => e.id === s.id && (e.onCv || job.submitted_at !== null));
			return entry ? [{ id: entry.id, heading: entryTitle(entry.type, entry.data), bullets: s.bullets.flatMap((id) => bullets.find((b) => b.id === id) ?? []), ...(s.coursework && { coursework: s.coursework }) }] : [];
		}),
		pdf: row.hash ? { hash: row.hash, size: row.pdf_size! } : null,
		pdfLater,
	};
}

/** What the owner sends for a job, ready to be copied and uploaded. */
export interface ToSend {
	/** What a form asks for about the owner; nothing for a mail. */
	details: { name: string; text: string }[];
	letter: string;
	mail: Mail | null;
	pdf: Cv["pdf"];
	pdfLater: Later | null;
	photoMissing: boolean;
	/** In the order of the form. */
	answers: { question: string; text: string }[];
	/** What the form asks besides, which nobody answered. */
	left: FormField[];
	/** Somebody saw the form; otherwise it may ask for more. */
	formSeen: boolean;
}

/** What there is to send for each of these jobs, by the job's id. */
export async function toSend(env: AppEnv, jobIds: readonly string[]): Promise<Map<string, ToSend>> {
	if (!jobIds.length) return new Map();
	const [{ name, phone, location, links, photo }, cvs, answers, forms] = await Promise.all([
		getBasics(env),
		rowsFor<{ job_id: string; hash: string | null; pdf_size: number; email: string; letter: string; mail: string | null; photo: number }>(
			env,
			`SELECT job_id, CASE WHEN (SELECT submitted_at FROM jobs_jobs WHERE id = jobs_cvs.job_id) IS NOT NULL OR ${FILE_FRESH} THEN pdf_hash END AS hash, pdf_size, ${emailOf("jobs_names.job_id = jobs_cvs.job_id")} AS email, letter, mail, photo FROM jobs_cvs WHERE job_id IN (SELECT value FROM json_each(?))`,
			jobIds,
		),
		rowsFor<{ job_id: string; question: string; text: string }>(env, "SELECT job_id, question, text FROM jobs_answers WHERE deleted_at IS NULL AND job_id IN (SELECT value FROM json_each(?)) ORDER BY position, id", jobIds),
		rowsFor<{ id: string; form: string | null }>(env, "SELECT id, form FROM jobs_jobs WHERE id IN (SELECT value FROM json_each(?))", jobIds),
	]);
	const later = new Map(await Promise.all(cvs.filter((c) => !c.hash).map(async (c) => [c.job_id, await whyLater(env, c.job_id)] as const)));
	return new Map(
		jobIds.map((id) => {
			const form = formOf(forms.find((f) => f.id === id)?.form ?? null);
			const place = (question: string) => (form && fieldFor(form, question) ? form.indexOf(fieldFor(form, question)!) : Infinity);
			const given = answers.filter((a) => a.job_id === id);
			const places = given.map((a) => place(a.question));
			const cv = cvs.find((c) => c.job_id === id);
			const details = [{ name: "Name", text: name }, { name: "Email", text: cv?.email ?? "" }, { name: "Phone", text: phone }, { name: "Location", text: location }, ...links.map((l) => ({ name: l.label || "Link", text: l.url }))];
			return [
				id,
				{
					details: cv?.mail ? [] : details.filter((d) => d.text),
					letter: cv?.letter ? signed(cv.letter, name) : "",
					mail: mailOf(cv?.mail ?? null),
					pdf: cv?.hash ? { hash: cv.hash, size: cv.pdf_size } : null,
					pdfLater: later.get(id) ?? null,
					photoMissing: !!cv?.photo && !photo,
					answers: given.map(({ question, text }, i) => ({ question, text, at: places[i] })).sort((a, b) => (a.at === b.at ? 0 : a.at - b.at)).map(({ question, text }) => ({ question, text })),
					left: questionsIn(form ?? []).filter((f) => !places.includes(form!.indexOf(f))),
					formSeen: form !== null || !!cv?.mail,
				},
			];
		}),
	);
}

/** The CV of this job should have the owner's photo and there is none. */
export const photoMissing = async (env: AppEnv, jobId: string): Promise<boolean> =>
	!!(await env.DB.prepare("SELECT 1 FROM jobs_cvs, jobs_basics WHERE jobs_cvs.job_id = ? AND jobs_cvs.photo = 1 AND jobs_basics.id = 1 AND jobs_basics.photo = ''").bind(jobId).first());

/** What is still open in the application of the job with the id `job` (SQL), each with the words for it. */
const gaps = (job: string): { is: string; says: string }[] => [
	{ is: `NOT EXISTS (SELECT 1 FROM jobs_cvs WHERE jobs_cvs.job_id = ${job})`, says: "it has no CV" },
	{
		is: `EXISTS (SELECT 1 FROM jobs_cvs, json_each(jobs_cvs.entries) s, json_each(s.value, '$.bullets') b JOIN jobs_bullets ON jobs_bullets.id = b.value JOIN jobs_entries ON jobs_entries.id = jobs_bullets.entry_id
			WHERE jobs_cvs.job_id = ${job} AND jobs_bullets.author = 'ai' AND jobs_bullets.deleted_at IS NULL AND jobs_entries.deleted_at IS NULL AND jobs_entries.on_cv = 1)`,
		says: "its CV has bullets the owner hasn't rewritten",
	},
	{ is: `EXISTS (SELECT 1 FROM jobs_answers WHERE jobs_answers.job_id = ${job} AND jobs_answers.author = 'ai' AND jobs_answers.deleted_at IS NULL)`, says: "it has form answers the owner hasn't accepted" },
	{ is: `EXISTS (SELECT 1 FROM jobs_items WHERE jobs_items.job_id = ${job} AND jobs_items.type = 'answer' AND jobs_items.state = 'open')`, says: "questions are waiting for the owner's answer" },
	{ is: `EXISTS (SELECT 1 FROM jobs_work WHERE jobs_work.job_id = ${job} AND jobs_work.kind = 'write' AND ${OPEN})`, says: "its Write work isn't done" },
];

/** SQL: something is open in the application of the job with the id `job` (SQL). From the last, as the bullets of a CV take the most reads. */
export const unfinished = (job: string): string => `(${gaps(job).map((g) => g.is).reverse().join(" OR ")})`;

export async function gapsOf(env: AppEnv, jobId: string): Promise<string[]> {
	const all = gaps("?1");
	const row = await env.DB.prepare(`SELECT ${all.map((g, i) => `${g.is} AS g${i}`).join(", ")}`).bind(jobId).first<Record<string, number>>();
	return all.filter((_, i) => row![`g${i}`]).map((g) => g.says);
}

const LISTED = "jobs_jobs.id IN (SELECT value FROM json_each(?))";

/**
 * Rolls the batch back when one of these jobs (JSON list of ids) that are ready by now has something open, or no file
 * that is up to date. `unsent`: those that come back from being sent, whose file could not follow the profile until
 * now; jobs/settle.ts makes it anew right after.
 */
export const readyGuard = (env: AppEnv, jobIds: string, unsent: string): D1PreparedStatement =>
	must(
		env,
		`NOT EXISTS (SELECT 1 FROM jobs_jobs WHERE ${LISTED} AND jobs_jobs.status = 'ready'
		   AND (${unfinished("jobs_jobs.id")} OR (jobs_jobs.id NOT IN (SELECT value FROM json_each(?))
		     AND NOT EXISTS (SELECT 1 FROM jobs_cvs WHERE jobs_cvs.job_id = jobs_jobs.id AND jobs_cvs.pdf_key IS NOT NULL AND ${FILE_FRESH}))))`,
		jobIds,
		unsent,
	);

/**
 * Submitting these jobs (JSON list of ids) freezes the files of their CVs: from now on nothing makes them anew. A
 * finished CV must be up to date (else the batch rolls back); the old file of one that isn't finished is let go, because
 * it isn't what is on the CV. A server that keeps no files has none to freeze.
 */
export const freezeFiles = (env: AppEnv, jobIds: string): D1PreparedStatement[] => [
	...(env.FILES ? [must(env, `NOT EXISTS (SELECT 1 FROM jobs_jobs JOIN jobs_cvs ON jobs_cvs.job_id = jobs_jobs.id WHERE ${LISTED} AND NOT ${FILE_FRESH} AND NOT ${unfinished("jobs_jobs.id")})`, jobIds)] : []),
	// `pdf_as_of` goes with it: should the job come back from being sent, the file is made again.
	env.DB.prepare(
		`UPDATE jobs_cvs SET pdf_key = NULL, pdf_hash = NULL, pdf_size = NULL, pdf_as_of = NULL
		 WHERE job_id IN (SELECT jobs_jobs.id FROM jobs_jobs JOIN jobs_cvs ON jobs_cvs.job_id = jobs_jobs.id WHERE ${LISTED} AND (NOT ${FILE_FRESH} OR ${unfinished("jobs_jobs.id")}))`,
	).bind(jobIds),
	env.DB.prepare(
		`UPDATE jobs_cvs SET sent = json_object('at', (SELECT submitted_at FROM jobs_jobs WHERE id = jobs_cvs.job_id), 'key', pdf_key, 'hash', pdf_hash, 'size', pdf_size)
		 WHERE job_id IN (SELECT value FROM json_each(?))`,
	).bind(jobIds),
];

/** For jobs (JSON list of ids) that turn out to have been submitted after all: the file that was sent then, whatever was made since. */
export const restoreFiles = (env: AppEnv, jobIds: string): D1PreparedStatement =>
	env.DB.prepare(
		`UPDATE jobs_cvs SET pdf_key = f.file ->> '$.key', pdf_hash = f.file ->> '$.hash', pdf_size = f.file ->> '$.size', pdf_as_of = NULL
		 FROM (SELECT jobs_cvs.job_id AS job, CASE WHEN jobs_cvs.sent ->> '$.at' = jobs_jobs.submitted_at THEN jobs_cvs.sent END AS file FROM jobs_cvs JOIN jobs_jobs ON jobs_jobs.id = jobs_cvs.job_id) AS f
		 WHERE jobs_cvs.job_id = f.job AND f.job IN (SELECT value FROM json_each(?))`,
	).bind(jobIds);

/** The very file: the one that was sent, or else the one that would be sent now; to look at, or with `save` to be saved. */
export async function cvFile(env: AppEnv, job: JobRow, save = false): Promise<Response> {
	const sent = job.submitted_at !== null;
	const open = sent ? [] : await gapsOf(env, job.id);
	const problem = sent || open.length ? open.join("; ") : await makeFile(env, job.id);
	if (problem) throw new HttpError(409, `There is no PDF for ${jobName(job)} yet: ${problem}`);
	const row = await env.DB.prepare("SELECT pdf_key, (SELECT name FROM jobs_basics WHERE id = 1) AS name FROM jobs_cvs WHERE job_id = ?").bind(job.id).first<{ pdf_key: string | null; name: string }>();
	const file = row?.pdf_key && (await env.FILES?.get(row.pdf_key));
	if (!row || !file) throw new HttpError(404, "No CV was sent from here for this job");
	return new Response(file.body, { headers: { "Content-Type": "application/pdf", "Content-Length": String(file.size), "Content-Disposition": disposition(save ? "attachment" : "inline", `${[`CV ${row.name}`.trim(), job.company].filter(Boolean).join(", ")}.pdf`) } });
}
