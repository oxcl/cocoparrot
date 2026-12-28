// The owner's website: told its pages, which are the owner's resumes and applications, whenever they changed. Nothing in the code that changes the
// profile knows of it: every 10 minutes what is public now is compared with what the website has. docs/jobs/WEBSITE.md
import { randomToken, sha256Hex, toBytes, hex } from "@coco/worker-kit";
import { HttpError, now, type AppEnv } from "./lib";
import { listResumes, publicSource } from "./cv/resumes";
import { chosen, type ChosenEntry, type Selection, type Source } from "./cv/selection";
import { emailOf } from "./cv/names";
import { selectionOf, SELECTION_COLUMNS, type SelectionRow } from "./cv/stored";
import { text, url } from "./validation";

export interface WebsiteHook {
	/** "" while no website is told. */
	url: string;
	/** What the website checks the signature with. */
	secret: string;
	sentAt: number | null;
	/** Why the last try failed; "" when it didn't. */
	problem: string;
}

/** What an entry says about itself that is for nobody's eyes but forms'. */
const NOT_PUBLIC = ["users", "reference"];

/** The CVs of applications that are ready or were sent: each has a page that only who has its address finds. */
async function applications(env: AppEnv) {
	const { results } = await env.DB.prepare(
		`SELECT ${SELECTION_COLUMNS}, jobs_names.name, ${emailOf("jobs_names.job_id = jobs_cvs.job_id")} AS email, COALESCE(jobs_companies.name, '') AS company, jobs_jobs.title, jobs_jobs.submitted_at
		 FROM jobs_cvs JOIN jobs_names ON jobs_names.job_id = jobs_cvs.job_id JOIN jobs_jobs ON jobs_jobs.id = jobs_cvs.job_id LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id WHERE jobs_jobs.deleted_at IS NULL AND (jobs_jobs.status = 'ready' OR jobs_jobs.submitted_at IS NOT NULL) ORDER BY jobs_names.name`,
	).all<SelectionRow & { name: string; email: string; company: string; title: string; submitted_at: number | null }>();
	return results.map((r) => ({
		// `application` is for the owner's dashboard; the website never shows it on the page.
		head: { path: `/${r.name}`, listed: false, email: r.email, application: { company: r.company, title: r.title, submittedAt: r.submitted_at } },
		selection: selectionOf(r),
	}));
}

/** The projects an application didn't pick. Its CV has no room for them, its page has: first those of the general resume, as they are there. */
function otherProjects(selection: Selection, general: Selection, { entries }: Source): ChosenEntry[] {
	const all = new Map(entries.filter((e) => e.type === "project" && e.onCv).map((e): [string, ChosenEntry] => [e.id, { id: e.id, bullets: [] }]));
	const others = new Map(general.entries.filter((e) => all.has(e.id)).map((e) => [e.id, e]));
	for (const [id, e] of all) if (!others.has(id)) others.set(id, e);
	for (const { id } of selection.entries) others.delete(id);
	return [...others.values()];
}

/** Everything the website shows, each page put together already. Null while the general resume, its main page, is empty. */
async function publicProfile(env: AppEnv): Promise<object | null> {
	const [source, resumes, sent] = await Promise.all([publicSource(env), listResumes(env), applications(env)]);
	const { basics } = source;
	const own = resumes.filter((r) => r.path).map((r) => ({ head: { path: r.path, ...(r.alias && { alias: `/${r.alias}` }), listed: true, email: r.email }, selection: r as Selection, more: [] as ChosenEntry[] }));
	const pages = [...own, ...sent.map((a) => ({ ...a, more: otherProjects(a.selection, resumes[0], source) }))]
		.map(({ head, selection, more }) => {
			const { headline, intro, sections, entries, skillGroups } = chosen({ ...selection, entries: [...selection.entries, ...more] }, source);
			return {
				...head,
				headline,
				intro,
				sections,
				entries: entries.map(({ id, type, data, bullets }) => ({
					id,
					type,
					data: Object.fromEntries(Object.entries(data).filter(([name]) => !NOT_PUBLIC.includes(name))),
					bullets: bullets.map((b) => ({ id: b.id, text: b.text, skills: b.skills })),
					...(more.some((m) => m.id === id) && { pageOnly: true }),
				})),
				skills: skillGroups.map(({ id, name, items }) => ({ id, group: name, items })),
			};
		});
	if (!pages[0].entries.length) return null;
	return { name: basics.name, location: basics.location, links: basics.links, languages: basics.languages.map(({ language, level }) => ({ language, level })), pages };
}

const read = (env: AppEnv) => env.DB.prepare("SELECT url, secret, sent_hash, sent_at, problem, current_as_of, (SELECT COALESCE(MAX(id), 0) FROM jobs_activity) AS newest FROM jobs_website_hook WHERE id = 1").first<{ url: string; secret: string; sent_hash: string | null; sent_at: number | null; problem: string | null; current_as_of: number | null; newest: number }>();

export async function getWebsiteHook(env: AppEnv): Promise<WebsiteHook> {
	const row = await read(env);
	return { url: row?.url ?? "", secret: row?.secret ?? "", sentAt: row?.sent_at ?? null, problem: row?.problem ?? "" };
}

/** Another address gets everything anew, with the same secret. An empty one ends it and forgets the secret. */
export async function setWebsiteHook(env: AppEnv, body: Record<string, unknown>): Promise<WebsiteHook> {
	const to = text(body.url, "url", 2000) && url(body.url, "url");
	if (to && !to.startsWith("https://")) throw new HttpError(400, "The address must begin with https://");
	const change = to
		? env.DB.prepare("INSERT INTO jobs_website_hook (id, url, secret) VALUES (1, ?1, ?2) ON CONFLICT (id) DO UPDATE SET url = ?1, sent_hash = NULL, sent_at = NULL, problem = NULL, current_as_of = NULL WHERE url <> ?1")
				.bind(to, randomToken(32))
		: env.DB.prepare("DELETE FROM jobs_website_hook");
	// CVs link to their own page only while there is one: those that aren't sent are made anew.
	await env.DB.batch([change, env.DB.prepare("UPDATE jobs_cvs SET pdf_as_of = NULL WHERE (SELECT submitted_at FROM jobs_jobs WHERE id = jobs_cvs.job_id) IS NULL")]);
	return getWebsiteHook(env);
}

async function sign(secret: string, words: string): Promise<string> {
	const key = await crypto.subtle.importKey("raw", toBytes(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
	return hex(new Uint8Array(await crypto.subtle.sign("HMAC", key, toBytes(words))));
}

/** Why it didn't arrive, or null. */
async function post(to: string, secret: string, body: string): Promise<string | null> {
	const time = Math.floor(now() / 1000);
	const headers = { "Content-Type": "application/json", "User-Agent": "CocoJobs/1.0", "X-Coco-Timestamp": String(time), "X-Coco-Signature": `sha256=${await sign(secret, `${time}.${body}`)}` };
	try {
		const res = await fetch(to, { method: "POST", headers, body, redirect: "manual", signal: AbortSignal.timeout(10_000) });
		await res.body?.cancel();
		return res.ok ? null : `The website answered ${res.status}`;
	} catch (err) {
		console.error("website not told", String(err));
		return "The website didn't answer";
	}
}

/** Tells the website when it doesn't have what is public now; `anyway` also when it does. */
export async function tellWebsite(env: AppEnv, anyway = false): Promise<void> {
	const hook = await read(env);
	// Every change writes an activity: without a newer one the website has it all.
	if (!hook || (hook.current_as_of === hook.newest && !anyway)) return;
	const profile = await publicProfile(env);
	if (!profile) {
		await env.DB.prepare("UPDATE jobs_website_hook SET problem = ? WHERE url = ?").bind("Your general resume is empty, and it is the main page", hook.url).run();
		return;
	}
	const body = JSON.stringify({ event: "profile", version: 3, profile });
	const hash = await sha256Hex(body);
	if (hash === hook.sent_hash && !anyway) {
		await env.DB.prepare("UPDATE jobs_website_hook SET current_as_of = ? WHERE url = ?").bind(hook.newest, hook.url).run();
		return;
	}
	const problem = await post(hook.url, hook.secret, body);
	// Unless the address became another one meanwhile.
	await (problem
		? env.DB.prepare("UPDATE jobs_website_hook SET problem = ? WHERE url = ?").bind(problem, hook.url)
		: env.DB.prepare("UPDATE jobs_website_hook SET problem = NULL, sent_hash = ?, sent_at = ?, current_as_of = ? WHERE url = ?").bind(hash, now(), hook.newest, hook.url)
	).run();
}

/** The owner asked for it now. */
export async function sendToWebsite(env: AppEnv): Promise<WebsiteHook> {
	await tellWebsite(env, true);
	const hook = await getWebsiteHook(env);
	if (!hook.url) throw new HttpError(409, "There is no address to send to yet");
	return hook;
}
