// Saving a job, once: the same address, or without one the same company, title and posting, is the same job.
// docs/jobs/API.md "Saving a job".
import { commitChange, record } from "../activity";
import { agentId, isOwner, type Caller } from "../caller";
import { companyKey } from "../companies";
import { once } from "../change";
import { insert, mustChange } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { requestedId } from "../profile/ids";
import type { Fields } from "../target";
import { requiredText } from "../validation";
import { startWork } from "../work/lifecycle";
import { FACTS, jobRow, readFacts, storeFacts, urlKey, type JobRow } from "./facts";
import { jobName } from "./known";
import { postingHash } from "./posting";

export const SAVE_FIELDS = [...FACTS, "source"];

const MUST_SEND = ["url", "company", "title", "location", "posting", "source"];

/** Checked and complete. What an agent leaves out about salary, language and visa it doesn't know. */
function readJob(caller: Caller, body: Fields): { facts: Fields; source: string } {
	const sent = Object.fromEntries(Object.entries(body).filter(([, v]) => v !== null && v !== ""));
	if (isOwner(caller)) {
		if (!sent.url && !sent.posting && !sent.title && !sent.company) throw new HttpError(400, "Give the title of the job, its company, its link or the text of its ad");
	} else {
		const missing = MUST_SEND.filter((name) => sent[name] === undefined);
		if (missing.length) {
			throw new HttpError(400, `Missing: ${missing.join(", ")}. A job needs ${MUST_SEND.join(", ")}; posting is the full text of the ad. If the ad doesn't say the location, send "unknown"`);
		}
	}
	const facts = { title: "", company: "", location: "", ...(isOwner(caller) ? {} : { salary: "unknown", language: "unknown", visa: "unknown" }), ...readFacts(sent) };
	return { facts, source: sent.source === undefined ? "" : requiredText(sent.source, "source", 200) };
}

/**
 * SQL: another job added as text is the same one. What one of the two doesn't say yet (the owner pasted a bare posting)
 * makes no difference.
 */
const SAME_TEXT = `SELECT jobs_jobs.id FROM jobs_jobs LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id
	WHERE jobs_jobs.deleted_at IS NULL AND jobs_jobs.url_key IS NULL AND jobs_jobs.posting_hash = ? AND ? IN ('', COALESCE(jobs_companies.name_key, ?)) AND ? IN ('', COALESCE(NULLIF(jobs_jobs.title, ''), ?))`;

export async function saveJob(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ job: JobRow; created: boolean; duplicate: boolean }> {
	const { id: sentId, ...rest } = body;
	const id = requestedId(caller, sentId);
	const { facts, source } = readJob(caller, rest);
	const key = facts.url ? urlKey(String(facts.url)) : null;
	const company = companyKey(String(facts.company));
	const sameText = [facts.posting ? await postingHash(String(facts.posting)) : null, company, company, facts.title, facts.title];

	const find = async (): Promise<JobRow | null> => {
		const same = key
			? env.DB.prepare("SELECT id FROM jobs_jobs WHERE id = ? OR url_key = ? ORDER BY id = ? DESC").bind(id, key, id)
			: env.DB.prepare(`SELECT id FROM (SELECT id, 0 AS n FROM jobs_jobs WHERE id = ? UNION ALL SELECT id, 1 FROM (${SAME_TEXT})) ORDER BY n`).bind(id, ...sameText);
		const there = await same.first<string>("id");
		return there ? jobRow(env, there) : null;
	};
	const { value, created } = await once(find, async () => {
		const stored = await storeFacts(env, facts);
		const at = now();
		const companyId = stored.company ? await env.DB.prepare("SELECT id FROM jobs_companies WHERE name_key = ?").bind(company).first<string>("id") : null;
		const row = {
			id,
			url: stored.url ?? null,
			url_key: key,
			company_id: companyId,
			title: stored.title,
			location: stored.location,
			source,
			posting_hash: stored.posting ?? null,
			form: stored.form ?? null,
			posted_on: stored.postedOn ?? null,
			salary: stored.salary ?? "",
			language: stored.language ?? "",
			visa: stored.visa ?? "",
			deadline: stored.deadline ?? null,
			status: "found",
			found_by: caller.name,
			agent_id: agentId(caller),
			run_id: runId,
			created_at: at,
			updated_at: at,
		};
		const name = jobName({ title: String(stored.title), company: String(stored.company), url: row.url as string | null });
		await commitChange(env, caller, [
			insert(env, "jobs_jobs", row, key ? "1" : `NOT EXISTS (${SAME_TEXT})`, ...(key ? [] : sameText)),
			mustChange(env),
			...startWork(env, JSON.stringify([id]), at),
			record(env, caller, { action: "job.add", kind: "found", targetType: "job", targetId: id, jobId: id, runId, summary: `${isOwner(caller) ? "Added" : "Found"} ${name}`, ...(isOwner(caller) && { before: { deleted: true }, after: { deleted: false } }) }, at),
		]);
		return jobRow(env, id);
	});
	// The owner's app sending its own job again isn't told that it was there before.
	return { job: value, created, duplicate: !created && value.id !== id };
}
