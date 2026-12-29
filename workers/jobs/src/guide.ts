// The guide agents read before anything else. It is made from what the code enforces (the rights, the
// routes), so it can't say something else than what happens. What a piece of work asks for
// comes with the work itself. A new agent gets the guide with its key, in its briefing.
import type { AgentInfo } from "./agents";
import { effectiveRights, isOwner, RIGHTS, type Agent, type Caller, type Right } from "./caller";
import { FORM_MEANS } from "./jobs/form";
import { priorityOf } from "./jobs/known";
import { HttpError, type AppEnv } from "./lib";
import { mayCall, type Route } from "./router";
import { activeSearch, type Search } from "./search";
import { FITS_PROFILE, listed, mustHaves, searchSentence, searchTitle } from "./searches";
import { getSettings } from "./settings";
import { toolNames } from "./tools";
import { CLAIM_MS, MAX_ATTEMPTS } from "./work/lifecycle";
import { RULES } from "./work/rules";

const RIGHT_MEANS: Record<Right, string> = {
	search: "find jobs and save them",
	work: "do the work: judge jobs, research companies, prepare applications, draft messages",
	manage: "change what the owner can, except what the rules below keep for the owner; includes search",
};

const bullets = (lines: readonly string[]) => lines.map((l) => `- ${l}`).join("\n");

function endpoints(agent: Agent, routes: readonly Route[]): string {
	return routes
		.flatMap((r) => {
			if (r.access === "owner" || !mayCall(agent, r.access)) return [];
			const takes = r.takes?.length ? ` Body: { ${[...r.takes, ...(r.aboutRuns || !agent.rights.has("search") ? [] : ["runId?"])].join(", ")} }.` : "";
			return [`\`${r.method} ${r.path}\`: ${r.guide}.${takes}`];
		})
		.map((l) => `- ${l}`)
		.join("\n");
}

const WORK = `## The work

\`POST /work/next\` gives you what is next, with everything you need and how it is done. Do it, hand in each piece with \`POST /work/:id/complete\`, and ask again, until nothing is left. You needn't choose, or know what else there is.

${bullets([
	`What you were given is yours for ${CLAIM_MS / 3_600_000} hours. Asking again before you handed it in gives you the same work with the same claims.`,
	`Work whose time runs out, or that you release, is a failed attempt. After ${MAX_ATTEMPTS} it stops and the owner is told.`,
	"A result that is refused with 400 costs nothing: read the error, fix the result and complete again with the same claim.",
	"Completing twice answers the first result again.",
	"409 means that the work is gone, done or someone else's. The error says which. Go on with the next.",
])}`;

const HOLDS_FOR_ALL = { sources: "Look here too", companies: "Watch the career pages of these companies", avoid: "Never bring these, whichever search they fit" } as const;

function lookingFor({ searches, ...lists }: Search): string {
	const parts = searches.length
		? [
				"Read the owner's profile first (`GET /profile`): it says what they can do, and so what fits them.",
				"Each search stands on its own: a job fits when it fits one of them whole. Look for every one of them in each run.",
				...searches.map((s, i) => {
					const named = s.kinds.filter((k) => k !== FITS_PROFILE);
					const kinds = [
						...(named.length ? [`Kind of work: ${listed(named)}. Titles differ, so look for everything of that kind, not only for these words`] : []),
						...(named.length < s.kinds.length ? ["Any kind of work the owner's profile qualifies them for. If the profile is too empty to tell, don't guess: say so under problems when you close the run"] : []),
					];
					return `### ${i + 1}. ${searchTitle(s)}\n\n${bullets([...(s.title ? [searchSentence(s)] : []), ...kinds, ...mustHaves(s), ...(s.note ? [`In the owner's words: ${s.note}`] : [])])}`.trim();
				}),
			]
		: ["The owner has no search switched on. Don't look for new jobs until there is one."];
	const forAll = (Object.keys(HOLDS_FOR_ALL) as (keyof typeof HOLDS_FOR_ALL)[]).flatMap((name) => (lists[name].length ? [`### ${HOLDS_FOR_ALL[name]}\n\n${bullets(lists[name])}`] : []));
	return ["## What the owner is looking for", ...parts, ...forAll].join("\n\n");
}

/** How many jobs an agent is asked for at once: few enough to keep the guide short. */
const FORMS_AT_ONCE = 25;

/** What agents have to know about application forms, with the jobs whose form nobody looked at yet, the best first. */
async function forms(env: AppEnv): Promise<string> {
	const which = "FROM jobs_jobs INDEXED BY jobs_formless WHERE deleted_at IS NULL AND form IS NULL AND url IS NOT NULL AND status IN ('found', 'shortlisted', 'preparing', 'ready')";
	const { results } = await env.DB.prepare(`SELECT id, title, url, COUNT(*) OVER () AS n ${which} ORDER BY ${priorityOf()} DESC, created_at DESC LIMIT ${FORMS_AT_ONCE}`).all<{ id: string; title: string; url: string; n: number }>();
	const parts = [
		"## The application form",
		`Every job goes with what its application form asks for, as \`form\`: ${FORM_MEANS}. The answers are written from it before the owner opens the form, so a field you leave out is one they have to answer on the spot. Only read the form: never fill it in or send it.`,
	];
	if (results.length) {
		parts.push(
			`### Forms that are missing\n\nThese ${results.length} jobs were saved without their form${results[0].n > results.length ? ` (${results[0].n} in all: when these are done, read the guide again for the next ones, until none is left)` : ""}. Do this first, before you look for new jobs: open the form of each and save it with \`PUT /jobs/:id/form\`. When you can't see one, save the word unknown, so that nobody is asked again.`,
			bullets(results.map((j) => `${j.id}: ${j.title || "a job"}, ${j.url}`)),
		);
	}
	return parts.join("\n\n");
}

/** `base`: the address of the API; null for who works through the tools of the MCP server. */
async function guideFor(env: AppEnv, agent: Agent, routes: readonly Route[], base: string | null): Promise<string> {
	const [search, settings] = await Promise.all([activeSearch(env), getSettings(env)]);
	const rights = RIGHTS.filter((r) => agent.rights.has(r));
	const parts = [
		`# Coco Jobs: guide for ${agent.name}`,
		"Coco Jobs finds jobs, researches companies and prepares applications for one person, the owner. Agents like you do the background work through this API. The owner decides, writes in their own words, submits and sends.",
		`## Calling it\n\n${base === null ? "You work through the tools of this MCP server. This guide calls them by their names, and each says itself what it takes. Answers are JSON." : `Every path below is under \`${base}\`. Send your key as \`Authorization: Bearer <key>\`. Send a \`User-Agent\` that names you, like \`User-Agent: CocoJobsAgent/1.0\`, with every request: Cloudflare stands in front of the API and refuses what some libraries send by themselves (Python's urllib). Bodies and answers are JSON.`} Times are epoch milliseconds, dates are like 2026-09-30, ids are UUIDs.${base === null ? "" : " A body may only have the fields named here."}`,
		`## What this key may do\n\n${bullets(rights.map((r) => `\`${r}\`: ${RIGHT_MEANS[r]}`))}`,
		`## Rules\n\n${bullets(RULES)}`,
		agent.rights.has("work") && WORK,
		agent.rights.has("search") && `## Runs\n\n${bullets([
			"Open a run when you start looking for jobs (`POST /runs`) and close it when you are finished (`POST /runs/:id/close`), so that the owner sees what came out of it.",
			base === null ? "Send its id as `runId` with every other tool that takes one." : "Send its id as `runId` in the body of every other write; a DELETE takes it as `?runId=`.",
			"List every job you looked at and didn't save under skipped, with the reason.",
		])}`,
		agent.rights.has("search") && (await forms(env)),
		agent.rights.has("search") && lookingFor(search),
		base !== null && `## Endpoints\n\n${endpoints(agent, routes)}`,
		`## Errors\n\nAn error is ${base === null ? "a text that begins with its number and says what is wrong and how to fix it" : '`{ "error": "what is wrong and how to fix it" }`'}.\n\n${bullets([
			"400: the request is wrong. Fix what the error names and send it again.",
			"401, 403: this key may not do this. Don't try again; the owner decides about rights.",
			...(base === null ? [] : ["403 with `error code: 1010` instead of JSON: Cloudflare refused your `User-Agent`, and your key is fine. Send the one named above and try again."]),
			"404: there is no such thing, for this key.",
			"409: it changed in the meantime, or isn't possible now. Read it again first.",
			"500, 502, 503: not your fault. Wait a minute and send the same request again. A job, a note, material, a run or a result is never added twice; before you repeat another POST, read whether the first one worked.",
		])}`,
		settings.guideText && `## From the owner\n\n${settings.guideText}`,
	];
	const text = `${parts.filter((p) => p !== false && p !== "").map((p) => String(p).trim()).join("\n\n")}\n`;
	return base === null ? toolNames(text, routes) : text;
}

/** An agent as the owner may look at the guide through it. */
async function agentById(env: AppEnv, id: string): Promise<Agent> {
	const row = await env.DB.prepare("SELECT name, rights FROM jobs_agents WHERE id = ?").bind(id).first<{ name: string; rights: string }>();
	if (!row) throw new HttpError(404, "No such agent");
	return { kind: "agent", id, name: row.name, rights: effectiveRights(JSON.parse(row.rights)) };
}

/** The guide of the calling agent. The owner reads that of one agent, or of a key with every right. */
export async function getGuide(env: AppEnv, caller: Caller, asked: string | undefined, routes: readonly Route[], base: string | null): Promise<string> {
	if (!isOwner(caller)) {
		if (asked !== undefined) throw new HttpError(403, "Only the owner can read the guide as another agent. Leave ?agent= out");
		return guideFor(env, caller, routes, base);
	}
	return guideFor(env, asked === undefined ? { kind: "agent", id: "", name: "an agent with every right", rights: new Set(RIGHTS) } : await agentById(env, asked), routes, base);
}

/**
 * Everything a new agent needs, as one text the owner gives to the assistant: what this is, the address, the key, how to
 * begin and the guide for its rights. It holds the key, so it exists only while the agent is being made.
 */
export async function briefing(env: AppEnv, { id, name, rights }: AgentInfo, key: string, routes: readonly Route[], base: string): Promise<string> {
	const guide = await guideFor(env, { kind: "agent", id, name, rights: effectiveRights(rights) }, routes, base);
	return [
		"# Your access to my Coco Jobs",
		"Coco Jobs is my own app for finding jobs and applying for them. You work for me in it as an agent, through its HTTP API. This text has your key and everything you need to begin.",
		`- Address: ${base}\n- Your name there: ${name}\n- Your key: ${key}`,
		`## How to begin\n\n${bullets([
			"You need to be able to send HTTP requests. If you can't, tell me.",
			"Send the key with every request in the `Authorization` header, and only to the address above. Treat it like a password: keep it where you keep secrets, and never put it in a file you share, a log, a web address or an answer.",
			"At the start of every run, read the guide again with the request below. It changes with what I am looking for and with what your key may do, so the guide you fetch counts, not the copy in this text.",
			"Work when I ask you to, or on the schedule we agree on.",
		])}\n\n\`\`\`sh\ncurl -H "Authorization: Bearer ${key}" ${base}/guide\n\`\`\``,
		`The guide as it was on ${new Date().toISOString().slice(0, 10)} follows.`,
		`---\n\n${guide}`,
	].join("\n\n");
}
