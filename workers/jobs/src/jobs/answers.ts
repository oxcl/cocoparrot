// Answers to the questions of an application form. An agent's text is a draft until the owner rewrites or accepts it;
// what is copied from the basics is ready at once and follows them until the application is sent.
import { isOwner, type Caller, type Owner } from "../caller";
import { editing, removing } from "../change";
import { emailOf } from "../cv/names";
import { must } from "../db";
import { syncRewrites } from "../items";
import { HttpError, type AppEnv } from "../lib";
import { deleted, plain, type Fields, type Target } from "../target";
import { requiredText } from "../validation";
import { partExists } from "../visible";

export const ANSWER_MAX = 10_000;

/** The basics a form asks for as they are. */
export const ANSWERABLE = ["name", "email", "phone", "location", "visa", "earliestStart"] as const;

export interface Answer {
	id: string;
	question: string;
	text: string;
	author: "ai" | "owner" | "basics";
	/** The agent's text the owner rewrote or accepted. */
	draft: string | null;
}

/** A job's answers as the caller may see them: an agent none that rests on material that is gone. */
export async function getAnswers(env: AppEnv, caller: Caller, jobId: string): Promise<Answer[]> {
	const which = isOwner(caller) ? "deleted_at IS NULL" : WELL_FOUNDED;
	return (await env.DB.prepare(`SELECT id, question, text, author, draft FROM jobs_answers WHERE job_id = ? AND ${which} ORDER BY position, id`).bind(jobId).all<Answer>()).results;
}

/** SQL: all the material in this JSON list of ids is there. */
export const allThere = (sources: string): string => `NOT EXISTS (SELECT 1 FROM json_each(${sources}) s WHERE NOT EXISTS (SELECT 1 FROM jobs_material WHERE jobs_material.id = s.value AND ${partExists("jobs_material")}))`;

/** SQL: the answer is there, and so is all the material it rests on. */
export const WELL_FOUNDED = `jobs_answers.deleted_at IS NULL AND ${allThere("jobs_answers.sources")}`;

const NOT_SENT = "(SELECT submitted_at FROM jobs_jobs WHERE id = jobs_answers.job_id) IS NULL";

export const answerTarget: Target = {
	type: "answer",
	table: "jobs_answers",
	fields: { text: plain("text"), author: plain("author"), draft: plain("draft"), deleted },
	stamped: true,
	async mayRestore(env, id) {
		if (!(await env.DB.prepare(`SELECT 1 FROM jobs_answers WHERE id = ? AND ${NOT_SENT}`).bind(id).first())) throw new HttpError(409, "The application was sent, so its answers stay as they are");
	},
	effects: (env, id, _, at) => [must(env, `EXISTS (SELECT 1 FROM jobs_answers WHERE id = ? AND ${NOT_SENT})`, id), syncRewrites(env, "jobs_answers", "jobs_answers.id = ?", [id], at)],
};

/** An agent's answer that the owner makes theirs: in other words, or (`words` null) as it is. */
export function settling(env: AppEnv, owner: Owner, a: Answer, words: unknown, jobId: string, at: number): D1PreparedStatement[] {
	const text = words === null ? a.text : requiredText(words, "text", ANSWER_MAX);
	const said = words === null ? { verb: "accept", summary: `Accepted the answer to: ${a.question}` } : { verb: "rewrite", summary: `Rewrote the answer to: ${a.question}` };
	return editing(env, owner, answerTarget, a.id, { text: a.text, author: a.author, draft: a.draft }, { text, author: "owner", draft: a.text }, { ...said, jobId }, at);
}

export const droppingAnswer = (env: AppEnv, owner: Owner, a: Answer, jobId: string, at: number): D1PreparedStatement[] =>
	removing(env, owner, answerTarget, a.id, { text: a.text, author: a.author, draft: a.draft }, { summary: `Dropped the answer to: ${a.question}`, jobId }, at);

/** Changed basics in the answers that are copies of them. A field that is emptied leaves its answers. */
export const copyToAnswers = (env: AppEnv, changed: Fields): D1PreparedStatement[] =>
	ANSWERABLE.filter((name) => name !== "email" && changed[name]).map((name) => env.DB.prepare(`UPDATE jobs_answers SET text = ? WHERE author = 'basics' AND basics = ? AND ${NOT_SENT}`).bind(changed[name], name));

/** The address in those answers: each application's own, or the one in the basics. For after either changed. */
export function emailToAnswers(env: AppEnv): D1PreparedStatement {
	const email = emailOf("jobs_names.job_id = jobs_answers.job_id");
	return env.DB.prepare(`UPDATE jobs_answers SET text = ${email} WHERE author = 'basics' AND basics = 'email' AND ${NOT_SENT} AND ${email} <> ''`);
}
