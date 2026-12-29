// People at a job, kept by the owner. Those that research found belong to the company and give way to newer ones
// (companies.ts); these stay.
import { add, edit, once, remove } from "../change";
import type { Owner } from "../caller";
import type { Contact } from "../companies";
import { insert } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { requestedId, usedId } from "../profile/ids";
import { deleted, plain, type Fields, type Target } from "../target";
import { requiredText, text } from "../validation";
import { jobRow } from "./facts";
import { jobName } from "./known";

export type Person = Omit<Contact, "matching">;

const READ = {
	name: (v: unknown) => requiredText(v, "name", 200),
	role: (v: unknown) => text(v, "role", 300),
	link: (v: unknown) => text(v, "link", 500),
	facts: (v: unknown) => text(v, "facts", 5000),
};
type PersonField = keyof typeof READ;
export const PERSON_FIELDS = Object.keys(READ) as PersonField[];

export const personTarget: Target = {
	type: "person",
	table: "jobs_people",
	fields: { name: plain("name"), role: plain("role"), link: plain("link"), facts: plain("facts"), deleted },
	stamped: true,
};

/** Checked and complete. */
export const readPerson = (body: Fields): Omit<Person, "id"> => ({ name: READ.name(body.name), role: READ.role(body.role), link: READ.link(body.link), facts: READ.facts(body.facts) });

export const listPeople = async (env: AppEnv, jobId: string): Promise<Person[]> =>
	(await env.DB.prepare("SELECT id, name, role, link, facts FROM jobs_people WHERE job_id = ? AND deleted_at IS NULL ORDER BY created_at, rowid").bind(jobId).all<Person>()).results;

const find = (env: AppEnv, id: string) => env.DB.prepare("SELECT id, name, role, link, facts, job_id FROM jobs_people WHERE id = ? AND deleted_at IS NULL").bind(id).first<Person & { job_id: string }>();

async function get(env: AppEnv, id: string): Promise<{ person: Person; job: { id: string; name: string } }> {
	const row = await find(env, id);
	if (!row) throw new HttpError(404, "No such person");
	const { job_id, ...person } = row;
	return { person, job: { id: job_id, name: jobName(await jobRow(env, job_id)) } };
}

export async function addPerson(env: AppEnv, owner: Owner, jobId: string, { id: sent, ...body }: Fields): Promise<{ value: Person; created: boolean }> {
	const id = requestedId(owner, sent);
	const person = readPerson(body);
	const job = await jobRow(env, jobId);
	const there = async () => {
		const row = await find(env, id);
		return row && { id: row.id, name: row.name, role: row.role, link: row.link, facts: row.facts };
	};
	return once(
		() => usedId(env, "jobs_people", id, there),
		async () => {
			const at = now();
			await add(env, owner, personTarget, id, insert(env, "jobs_people", { id, job_id: jobId, ...person, created_at: at, updated_at: at }), { ...person }, { summary: `Added ${person.name} to ${jobName(job)}`, jobId });
			return { id, ...person };
		},
	);
}

export async function updatePerson(env: AppEnv, owner: Owner, id: string, body: Fields): Promise<Person> {
	const { person, job } = await get(env, id);
	const to = Object.fromEntries(PERSON_FIELDS.filter((name) => body[name] !== undefined).map((name) => [name, READ[name](body[name])]));
	await edit(env, owner, personTarget, id, { ...person }, to, { summary: `Changed ${person.name} at ${job.name}`, jobId: job.id });
	return { ...person, ...to };
}

export async function deletePerson(env: AppEnv, owner: Owner, id: string): Promise<void> {
	const { person: { id: _, ...fields }, job } = await get(env, id);
	await remove(env, owner, personTarget, id, fields, { summary: `Removed ${fields.name} from ${job.name}`, jobId: job.id });
}
