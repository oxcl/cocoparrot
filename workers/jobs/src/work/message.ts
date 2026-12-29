// Message: drafts what the owner may write to the people at a company they applied to. One piece for a job, whatever
// number of messages it waits for. The owner says each in their own words and sends it. docs/jobs/API.md "Messages".
import { record } from "../activity";
import { getResearch } from "../companies";
import { must } from "../db";
import { getCv } from "../jobs/application";
import { jobRow } from "../jobs/facts";
import { jobName } from "../jobs/known";
import { UNDRAFTED } from "../jobs/messages";
import { HttpError, type AppEnv } from "../lib";
import { getProfile } from "../profile/overview";
import { tell } from "../push";
import { list, object, requiredText, text, url, uuid } from "../validation";
import { partExists } from "../visible";
import type { Kind } from "./kind";
import { jobForWork, readMaterialIds } from "./payload";

/** A note that goes with an invitation on LinkedIn holds no more, and what is short is read. */
export const MESSAGE_MAX = 300;

interface Asked {
	id: string;
	name: string;
	role: string;
	link: string;
	facts: string;
	matching: string;
}

/** The messages of a job that nobody has written anything for, by the id of their item. */
const undrafted = async (env: AppEnv, jobId: string): Promise<Asked[]> =>
	(await env.DB.prepare(`SELECT jobs_items.id, name, role, link, facts, matching FROM jobs_items JOIN jobs_contacts ON jobs_contacts.id = jobs_items.ref_id WHERE jobs_items.job_id = ? AND ${UNDRAFTED} ORDER BY jobs_items.created_at, jobs_items.rowid`).bind(jobId).all<Asked>()).results;

/** What the owner wrote to others, newest first: how they sound. */
const ownMessages = async (env: AppEnv): Promise<string[]> =>
	(await env.DB.prepare("SELECT text FROM jobs_messages WHERE text <> '' ORDER BY updated_at DESC, id LIMIT 10").all<{ text: string }>()).results.map((r) => r.text);

/** Where somebody can be written to: a web address, or a mail address as `mailto:` or by itself. */
function readReach(v: unknown, what: string): string {
	const said = text(v, what, 500).replace(/^mailto:/i, "");
	return /^[^\s@/:]+@[^\s@/:]+\.[^\s@/:]+$/.test(said) || !said ? said : url(said, what);
}

export const message: Kind = {
	about: "Draft what the owner may write to people at a company they have applied to, and find out where each can be written to.",
	gives: "in the piece job (with posting and notes), people (each to write to: id, name, role, link, facts, matching), research, and cv (the application that was sent, with its letter); for all of them profile, ownMessages (what the owner wrote to others: write as they do) and rules (what the owner said holds for all applications, or \"\")",
	fields: {
		messages: `one for each of people: { id (theirs), text (at most ${MESSAGE_MAX} characters; they are counted), sources: [ids of the material it uses], reach (where the owner can write to them: the web address of their own profile, on LinkedIn for example, or their public work email; "" when you found neither) }`,
	},
	example: {
		messages: [
			{
				id: "6f1d1f3e-0000-4000-a000-000000000001",
				text: "Hi Ada, I just applied for the Android job at Example Maps. Your talk about offline maps was close to what I did last year: the offline cache of a maps app. What do you do with a route that is closed while someone rides it without a network?",
				sources: ["6f1d1f3e-0000-4000-a000-000000000003"],
				reach: "https://www.linkedin.com/in/ada-example",
			},
		],
	},
	rules: [
		"The owner says it in their own words before it goes out. Your draft gives them what to say.",
		"In the first person, to this one person: their first name, that the owner applied and for which job, the one thing of the owner's work that has to do with theirs, and at the end one question or wish that is easy to answer.",
		"Never generic. Find a problem that this person has at work and that the owner had too: name both, and ask about exactly that. Facts is a start: look up what they build, said or wrote, and what others doubt about it. Then put another name and company into your draft. If it still works, write it anew. Questions such as what was hardest, what they are proud of or what a day looks like fit everybody.",
		"Plain and concrete, as one writes to a colleague: no praise, no phrases, no repeat of the cover letter, nothing about visa or salary, no link and no name under it.",
		"What it says about the owner is in the profile, and what it says about the other person is in facts, or you looked it up. An entry with onCv false stays out.",
		"Two people at one company may show each other what they got: say something different to each.",
		"Look for reach yourself: link shows who they are, and is often only an article about them. Be sure that it is the same person, by the company and the role. Never put an email address together from a pattern.",
		"Write in English, unless the posting or the owner's rules want another language.",
	],

	async shared(env, agent) {
		const [profile, own] = await Promise.all([getProfile(env, agent), ownMessages(env)]);
		return { profile, ownMessages: own };
	},

	async payload(env, agent, work) {
		const row = await jobRow(env, work.job_id!);
		const [job, people, { research }, cv] = await Promise.all([jobForWork(env, row), undrafted(env, row.id), getResearch(env, row.company_id), getCv(env, agent, row)]);
		return { job, people, research, cv };
	},

	async complete(env, agent, work, body, runId, at) {
		const jobId = work.job_id!;
		const people = await undrafted(env, jobId);
		const sent = list(body.messages, "messages", 20, (item, what) => {
			const m = object(item, what, ["id", "text", "sources", "reach"]);
			const words = requiredText(m.text, `${what}.text`, 5000);
			// Counted here, because models can't.
			if (words.length > MESSAGE_MAX) throw new HttpError(400, `${what}.text has ${words.length} characters, and at most ${MESSAGE_MAX} are taken. Write it anew with at most ${Math.floor(MESSAGE_MAX / 7)} words in all: say one thing well instead of shortening everything`);
			return { id: uuid(m.id, `${what}.id`), draft: words, sources: m.sources, reach: readReach(m.reach, `${what}.reach`), what };
		});
		const twice = sent.find((m, i) => sent.findIndex((o) => o.id === m.id) !== i);
		if (twice) throw new HttpError(400, `${twice.what}: there are two messages for ${twice.id}`);
		const missing = people.find((p) => !sent.some((m) => m.id === p.id));
		if (missing) throw new HttpError(400, `messages has none for ${missing.name} (${missing.id})`);
		// Of those given out, the owner may have written some themselves meanwhile.
		const drafts = await Promise.all(sent.filter((m) => people.some((p) => p.id === m.id)).map(async ({ what, sources, ...m }) => ({ ...m, sources: await readMaterialIds(env, sources, `${what}.sources`) })));
		const name = jobName(await jobRow(env, jobId));
		const [json, count] = [JSON.stringify(drafts), drafts.length === 1 ? "1 message" : `${drafts.length} messages`];
		return {
			result: { job: { id: jobId }, messages: drafts.map(({ id }) => ({ id })) },
			statements: [
				// What the checks above were made for is still so.
				must(env, `NOT EXISTS (SELECT 1 FROM json_each(?) m WHERE NOT EXISTS (SELECT 1 FROM jobs_items WHERE jobs_items.id = m.value ->> '$.id' AND ${UNDRAFTED}))`, json),
				must(env, `NOT EXISTS (SELECT 1 FROM json_each(?) m, json_each(m.value, '$.sources') s WHERE NOT EXISTS (SELECT 1 FROM jobs_material WHERE jobs_material.id = s.value AND ${partExists("jobs_material")}))`, json),
				env.DB.prepare(
					`INSERT INTO jobs_messages (id, draft, sources, reach, updated_at) SELECT value ->> '$.id', value ->> '$.draft', value -> '$.sources', value ->> '$.reach', ? FROM json_each(?) WHERE 1
					 ON CONFLICT (id) DO UPDATE SET draft = excluded.draft, sources = excluded.sources, reach = excluded.reach, updated_at = excluded.updated_at`,
				).bind(at, json),
				record(env, agent, { action: "job.message", targetType: "job", targetId: jobId, jobId, runId, summary: `Drafted ${count} for ${name}` }, at),
			],
			after: () => tell(env, "write", `${name}: ${count} to say in your words.`),
		};
	},
};
