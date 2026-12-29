// Write: puts the CV for a job together from the profile, and drafts what is missing. What an agent writes here never
// goes out as it is: every draft and every question becomes an item on Today. docs/jobs/API.md "Writing rules".
import { normalize } from "@coco/items";
import { record, type Entered } from "../activity";
import type { Agent } from "../caller";
import { cvContent } from "../cv/content";
import { emailOf, nameFor } from "../cv/names";
import { renderCv } from "../cv/pdf";
import { generalResume, listResumes, publicSource } from "../cv/resumes";
import { onlyOnce, readCoursework, readHeadline, readIntroId, readSections, readSkillGroups, SECTIONS, type ChosenEntry, type Selection } from "../cv/selection";
import { getResearch } from "../companies";
import { must } from "../db";
import { ANSWER_MAX, ANSWERABLE, WELL_FOUNDED } from "../jobs/answers";
import { getCv, signed } from "../jobs/application";
import { jobRow } from "../jobs/facts";
import { checkAnswer, fieldFor, formOf } from "../jobs/form";
import { jobName } from "../jobs/known";
import { openItems, syncRewrites } from "../items";
import { HttpError, newId, type AppEnv } from "../lib";
import { getBasics } from "../profile/basics";
import { listBullets, readAngle, readDraft, readSkills, readSources, type Bullet } from "../profile/bullets";
import { listEntries } from "../profile/entries";
import { getProfile } from "../profile/overview";
import { tell, tellNowAndThen } from "../push";
import type { Fields } from "../target";
import { list, mailAddress, number, object, oneLine, oneOf, requiredText, uuid, yesNo } from "../validation";
import { partExists } from "../visible";
import type { Kind } from "./kind";
import { startNextRound } from "./lifecycle";
import { overlap } from "./overlap";
import { jobForWork, readMaterialIds } from "./payload";

/** What a CV may hold at most, far above any real one. A job may have as many drafts as fit on it. */
const MAX_ENTRIES = 60;
const MAX_BULLETS = 30;
/** From how much overlap on a draft only rewords a bullet of the owner, and two lines of a CV say the same thing. */
const REWORDED = 0.6;
const SAID_TWICE = 0.5;
const LETTER_MAX = 4000;

/** Form answers in the owner's own words, newest first, except those that rest on material that is gone. */
async function ownAnswers(env: AppEnv): Promise<{ question: string; text: string; sources: string[] }[]> {
	const { results } = await env.DB.prepare(`SELECT question, text, sources FROM jobs_answers WHERE author = 'owner' AND ${WELL_FOUNDED} ORDER BY updated_at DESC, id LIMIT 100`).all<{
		question: string;
		text: string;
		sources: string;
	}>();
	return results.map((r) => ({ ...r, sources: JSON.parse(r.sources) }));
}

/** The answers this job has from the round before. */
const previousAnswers = async (env: AppEnv, jobId: string) =>
	(await env.DB.prepare(`SELECT question, text, author FROM jobs_answers WHERE job_id = ? AND ${WELL_FOUNDED} ORDER BY position, id`).bind(jobId).all<{ question: string; text: string; author: string }>()).results;

/** What the owner was asked for this job, with the answer. */
const asked = async (env: AppEnv, jobId: string) =>
	(
		await env.DB.prepare(
			`SELECT jobs_items.data ->> '$.question' AS question, (SELECT text FROM jobs_material WHERE jobs_material.id = jobs_items.ref_id AND ${partExists("jobs_material")}) AS answer
			 FROM jobs_items WHERE jobs_items.type = 'answer' AND jobs_items.job_id = ? AND jobs_items.state <> 'cancelled' ORDER BY jobs_items.created_at, jobs_items.rowid`,
		)
			.bind(jobId)
			.all<{ question: string; answer: string | null }>()
	).results;

interface Draft {
	id: string;
	key: string;
	entryId: string;
	text: string;
	sources: string[];
	skills: string[];
	angle: string;
}

async function readDrafts(env: AppEnv, agent: Agent, v: unknown): Promise<Draft[]> {
	const drafts = list(v ?? [], "drafts", MAX_ENTRIES * MAX_BULLETS, (item, what) => {
		const d = object(item, what, ["key", "entryId", "text", "sources", "skills", "angle"]);
		return {
			id: newId(),
			key: oneLine(d.key, `${what}.key`, 100),
			entryId: uuid(d.entryId, `${what}.entryId`),
			text: readDraft(d.text, `${what}.text`),
			sent: { sources: d.sources, what: `${what}.sources` },
			skills: readSkills(d.skills),
			angle: readAngle(d.angle),
		};
	});
	const twice = drafts.find((d, i) => drafts.findIndex((o) => o.key === d.key) !== i);
	if (twice) throw new HttpError(400, `Two drafts have the key ${twice.key}. Give each its own`);
	return Promise.all(drafts.map(async ({ sent, ...d }) => ({ ...d, sources: await readSources(env, agent, d.entryId, sent.sources, sent.what) })));
}

/** The selection with ids in place of the keys of drafts: only entries that may be on CVs, and in them only their own bullets, by the owner or drafted for this very job. */
async function readCv(env: AppEnv, agent: Agent, jobId: string, v: unknown, drafts: readonly Draft[]) {
	const cv = object(v, "cv", ["headline", "introId", "sections", "entries", "skillGroups", "photo"]);
	const [basics, general, entries, bullets, { results: ours }] = await Promise.all([
		getBasics(env),
		generalResume(env),
		listEntries(env, agent),
		listBullets(env),
		env.DB.prepare("SELECT id FROM jobs_bullets WHERE draft_job_id = ? AND deleted_at IS NULL").bind(jobId).all<{ id: string }>(),
	]);
	// What isn't said is as on the general resume.
	const rest = {
		headline: cv.headline === undefined ? general.headline : readHeadline(cv.headline, "cv.headline"),
		introId: readIntroId(cv.introId, "cv.introId", basics),
		sections: cv.sections === undefined ? general.sections : readSections(cv.sections, "cv.sections"),
		skillGroups: cv.skillGroups === undefined ? general.skillGroups : readSkillGroups(cv.skillGroups, "cv.skillGroups", basics),
		photo: cv.photo === undefined ? false : yesNo(cv.photo, "cv.photo"),
	};

	for (const d of drafts) {
		const has = bullets.find((b) => b.author === "owner" && b.entryId === d.entryId && overlap(b.text, d.text) >= REWORDED);
		if (has) throw new HttpError(400, `The draft ${d.key} only rewords the owner's bullet ${has.id} ("${has.text}"). Use that one by its id, or leave the draft out`);
	}

	const used = new Set<string>();
	const unique = onlyOnce();
	const once = (id: string, what: string) => {
		used.add(unique(id, what));
		return id;
	};
	const selection = list(cv.entries, "cv.entries", MAX_ENTRIES, (item, what): ChosenEntry => {
		const e = object(item, what, ["id", "bullets", "coursework"]);
		const entryId = once(uuid(e.id, `${what}.id`), `${what}.id`);
		const entry = entries.find((x) => x.id === entryId);
		if (!entry) throw new HttpError(400, `${what}.id: there is no entry ${entryId}`);
		if (!entry.onCv) throw new HttpError(400, `${what}.id: the owner keeps the entry ${entryId} off CVs. Leave it out`);
		const chosen = list(e.bullets ?? [], `${what}.bullets`, MAX_BULLETS, (b, where) => {
			const draft = drafts.find((d) => d.key === b);
			if (draft) {
				if (draft.entryId !== entryId) throw new HttpError(400, `${where}: the draft ${draft.key} belongs to the entry ${draft.entryId}. Put it there`);
				return once(draft.id, where);
			}
			const bullet = bullets.find((x) => x.id === b && x.entryId === entryId);
			if (!bullet) throw new HttpError(400, `${where} must be the id of a bullet of this entry, or the key of one of the drafts`);
			if (bullet.author === "ai" && !ours.some((x) => x.id === bullet.id)) {
				throw new HttpError(400, `${where}: the owner hasn't rewritten this bullet, and it wasn't drafted for this job. Use a bullet with author owner, or draft your own`);
			}
			return once(bullet.id, where);
		});
		const lines = chosen.map((id) => [...drafts, ...bullets].find((b) => b.id === id)!.text);
		lines.forEach((line, i) => {
			const other = lines.findIndex((l, k) => k < i && overlap(l, line) >= SAID_TWICE);
			if (other >= 0) throw new HttpError(400, `${what}.bullets says the same thing twice: "${lines[other]}" and "${line}". Keep the one that fits this job better`);
		});
		const coursework = readCoursework(e.coursework, `${what}.coursework`, entry);
		return { id: entryId, bullets: chosen, ...(coursework && { coursework }) };
	});
	if (!selection.length) throw new HttpError(400, "cv.entries is empty: a CV needs at least one entry");
	const unused = drafts.find((d) => !used.has(d.id));
	if (unused) throw new HttpError(400, `The draft ${unused.key} isn't on the CV. Put its key among the bullets of its entry, or leave it out`);
	return { ...rest, selection };
}

/** Refuses a CV that is longer than its page: what to leave out for this job is the agent's to choose, not the drawing's. */
async function onOnePage(env: AppEnv, selection: Selection, drafts: readonly { id: string; entryId: string; text: string }[], at: number): Promise<void> {
	const source = await publicSource(env);
	// As it will be once the owner has rewritten the drafts, of this round and earlier ones.
	const bullets = [...source.bullets, ...drafts.map((d) => ({ ...d }) as Bullet)].map((b) => ({ ...b, author: "owner" as const }));
	// The photo takes its room also while there is none.
	const basics = { ...source.basics, photo: source.basics.photo || "none" };
	const drawn = await renderCv(cvContent(selection, { ...source, basics, bullets }, { email: "someone@example.com", website: "https://example.com/some-page" }, at));
	// What else keeps it from being drawn is the owner's to see to (jobs/settle.ts). A detail of an education isn't chosen here.
	const tooMuch = "leftOut" in drawn ? drawn.leftOut.filter((l) => l.of !== "details") : [];
	if (tooMuch.length) throw new HttpError(400, `The CV is longer than one page. There is no room for: ${tooMuch.map((l) => `${l.of === "skills" ? "the skills " : ""}"${l.text}"`).join("; ")}. Without exactly these it fits, so leave them out, or other things that are as long. A draft that is left out goes from drafts too`);
}

/** The address this application shows, which goes with its name from now on. */
async function emailFor(env: AppEnv, jobId: string): Promise<string> {
	await nameFor(env, "job_id", jobId);
	return (await env.DB.prepare(`SELECT ${emailOf("jobs_names.job_id = ?")} AS email`).bind(jobId).first<string>("email"))!;
}

async function readAnswers(env: AppEnv, jobId: string, v: unknown) {
	const form = formOf((await jobRow(env, jobId)).form) ?? [];
	const basics = { ...(await getBasics(env)), email: await emailFor(env, jobId) };
	const answers = list(v ?? [], "answers", 50, (item, what) => {
		const a = object(item, what, ["question", "basics", "text", "sources"]);
		const asked = requiredText(a.question, `${what}.question`, 1000);
		const field = fieldFor(form, asked);
		const question = field?.question ?? asked;
		const text = a.text === undefined ? null : requiredText(a.text, `${what}.text`, ANSWER_MAX);
		if (field && text !== null) checkAnswer(field, text, `${what}.text`);
		if (a.basics === undefined) {
			const sources = [...new Set(list(a.sources ?? [], `${what}.sources`, 50, uuid))];
			if (!sources.length) throw new HttpError(400, `${what}.sources is missing: name the material this answer is based on, or send { question, basics } to copy a field of the basics`);
			return { what, question, author: "ai", text: text ?? requiredText(a.text, `${what}.text`, ANSWER_MAX), basics: null, sources };
		}
		if (a.sources !== undefined) throw new HttpError(400, `${what}: send either basics or sources, not both`);
		const from = oneOf(a.basics, `${what}.basics`, ANSWERABLE);
		if (!basics[from]) throw new HttpError(400, `${what}.basics: the owner hasn't filled in ${from}. Ask it as a question instead`);
		// Said in the words of the form ("No" for a visa), it isn't a copy any more, and the owner looks at it.
		if (text !== null) return { what, question, author: "ai", text, basics: null, sources: [] };
		if (field) checkAnswer(field, basics[from], `${what}.basics`);
		return { what, question, author: "basics", text: basics[from], basics: from, sources: [] };
	});
	const ids = JSON.stringify(answers.flatMap((a) => a.sources));
	const { results } = await env.DB.prepare(`SELECT id FROM jobs_material WHERE id IN (SELECT value FROM json_each(?)) AND ${partExists("jobs_material")}`).bind(ids).all<{ id: string }>();
	for (const a of answers) {
		const missing = a.sources.find((id) => !results.some((m) => m.id === id));
		if (missing) throw new HttpError(400, `${a.what}.sources: there is no material ${missing}`);
	}
	return answers;
}

/** The cover letter with what it rests on. */
async function readLetter(env: AppEnv, v: unknown) {
	if (v === undefined || v === null) throw new HttpError(400, "letter is missing: every application has a cover letter");
	const l = object(v, "letter", ["text", "sources", "max"]);
	const letter = requiredText(l.text, "letter.text", LETTER_MAX);
	const max = l.max === undefined || l.max === null ? 0 : number(l.max, "letter.max", 0, LETTER_MAX, true);
	// Counted here, because models can't. Some forms count a new line as two.
	const long = signed(letter, (await getBasics(env)).name).replace(/\n/g, "\r\n").length;
	if (max && long > max) {
		throw new HttpError(400, `letter.text has ${long} characters with the owner's name under it, and the form takes ${max}. Write it anew with at most ${Math.floor(max / 8)} words in all: say one thing well instead of shortening everything`);
	}
	return { text: letter, sources: await readMaterialIds(env, l.sources, "letter.sources") };
}

/** Where the application goes when it is a mail: { to, subject }, or null. */
async function readMail(env: AppEnv, jobId: string, v: unknown): Promise<{ to: string; subject: string } | null> {
	// An empty form is a job one applies to by mail (jobs/form.ts).
	if (v === undefined && formOf((await jobRow(env, jobId)).form)?.length === 0) throw new HttpError(400, "mail is missing: one applies for this job by mail. Send { to, subject }, or null when there is a form after all");
	if (v === undefined || v === null) return null;
	const m = object(v, "mail", ["to", "subject"]);
	const to = typeof m.to === "string" && m.to.trim().toLowerCase() === "unknown" ? "" : mailAddress(m.to ?? "", "mail.to");
	return { to, subject: oneLine(m.subject, "mail.subject", 200) };
}

async function readQuestions(env: AppEnv, agent: Agent, v: unknown) {
	const entries = await listEntries(env, agent);
	return list(v ?? [], "questions", 20, (item, what) => {
		const q = object(item, what, ["question", "why", "entryId"]);
		const entryId = q.entryId === undefined || q.entryId === null ? null : uuid(q.entryId, `${what}.entryId`);
		if (entryId && !entries.some((e) => e.id === entryId)) throw new HttpError(400, `${what}.entryId: there is no entry ${entryId}`);
		return { question: requiredText(q.question, `${what}.question`, 1000), reason: requiredText(q.why, `${what}.why`, 1000), entryId };
	});
}

/** One notice for all there is to write now. When nothing is, the job is ready and that is the news. A further round was asked for, so its end is always news. */
async function tellWhatToWrite(env: AppEnv, jobId: string, name: string): Promise<void> {
	const row = await env.DB.prepare("SELECT COALESCE(SUM(type = 'rewrite'), 0) AS texts, COALESCE(SUM(type = 'answer'), 0) AS questions FROM jobs_items WHERE job_id = ? AND state = 'open' AND type IN ('rewrite', 'answer')")
		.bind(jobId)
		.first<{ texts: number; questions: number }>();
	const { texts, questions } = row!;
	const said = [texts && `${texts} ${texts === 1 ? "text" : "texts"} to rewrite`, questions && `${questions} ${questions === 1 ? "question" : "questions"} to answer`].filter(Boolean);
	if (!said.length) return;
	const again = await env.DB.prepare("SELECT COUNT(*) AS n FROM jobs_work WHERE kind = 'write' AND status = 'done' AND job_id = ?").bind(jobId).first<number>("n");
	await (again! > 1 ? tell : tellNowAndThen)(env, "write", `${name}: ${said.join(" and ")}.`);
}

export const write: Kind = {
	about: "Put together the CV for a job that fits from what the profile holds, and write the cover letter and the answers to the application form.",
	gives:
		"in the piece job (with posting, notes and form: what the application form asks for, or null when nobody saw it), email (the address of the owner for this application: use it, not the one in basics, wherever one is needed), research, contacts, and from earlier rounds for this job, else null or empty: previousCv (then start from that), previousAnswers, asked (what the owner was asked, with the answer or null); beside it profile (entries with material and bullets, basics, general material), resumes (the owner's own, the general one first: your starting point), ownAnswers (form answers the owner wrote for any job, with their sources) and rules (what the owner said holds for all applications, or \"\")",
	fields: {
		cv: `{ headline? (the title under the owner's name, like Backend Developer), introId? (one of basics.intros), entries: [{ id, bullets: [id of a bullet, or key of a draft], coursework? (names of an education's, left out: all) }], skillGroups? ([{ id, items: [ids of skills] }] of jobs_basics.skillGroups), sections? (their order, of ${SECTIONS.join(", ")}), photo? (true: with the owner's photo; left out: without) }, everything in the order it appears. Without headline, skillGroups or sections they are as on the general resume`,
		drafts: `list of new bullets, as many as the job needs: { key (your own name for it, used in cv), entryId, text, sources: [ids of material], skills?, angle? }`,
		answers: `the form's questions you can answer: { question, basics: ${ANSWERABLE.join(", ")} } to copy a field, the same with text to say that field in the words of the form, or { question, text, sources: [ids of material] }. They replace what agents answered before; what the owner wrote stays`,
		letter: "the cover letter, always: { text, sources: [ids of material it uses], max (the most characters the form takes, when job.form, the rules, the owner's notes on this job or the posting say so for this job or the site it is on; else 0) }. It replaces the one before. The characters are counted, and one that is longer than max is refused",
		mail: "when one applies by mail, else null: { to (the address the posting or the company's page says to write to, word for word; unknown when neither does, never a guess), subject (as the posting wants it; else the title of the job and the owner's name) }. The letter is the text of this mail then",
		questions: "what the material doesn't answer: { question, why, entryId? }. The owner is asked",
	},
	example: {
		cv: { headline: "Android Developer", entries: [{ id: "6f1d1f3e-0000-4000-a000-000000000001", bullets: ["6f1d1f3e-0000-4000-a000-000000000002", "offline"] }] },
		drafts: [{ key: "offline", entryId: "6f1d1f3e-0000-4000-a000-000000000001", text: "Built the offline cache of a maps app", sources: ["6f1d1f3e-0000-4000-a000-000000000003"], skills: ["Kotlin"] }],
		answers: [{ question: "When can you start?", basics: "earliestStart" }],
		letter: { text: "Dear Example Maps team,\n\nYour app has to work where there is no network. I built the offline cache of a maps app.\n\nKind regards,", sources: ["6f1d1f3e-0000-4000-a000-000000000003"], max: 0 },
		questions: [{ question: "How many people used the app?", why: "The posting asks for work at scale" }],
	},
	rules: [
		"Begin with the resume that is closest to the job, and change what makes it fit this one: the headline, the intro, which entries, bullets and skills, and their order. The headline is true of the owner and close to what the posting calls the role.",
		"Only entries with onCv true go on the CV. The others are for form answers.",
		"Bullets the owner wrote (author owner) come first, then another version that the owner wrote.",
		"Prefer those: the owner has to rewrite every draft. Where none says what this job asks for and the material does, draft one. There is no limit. A draft of an earlier round is used by its id.",
		"A draft that only rewords a bullet of the owner is refused, and so is a CV that says the same thing twice, in two versions of a bullet for example.",
		"Every draft names the material it rests on, of the same entry or general. Without a source it is refused.",
		"A draft never goes out as it is: the owner rewrites it in their own words first.",
		"A draft is one line of at most 25 words. It begins with a verb and says what the owner did and what came of it, with the numbers the material has, in plain words. It claims nothing its sources don't say: that the posting asks for something is no sign that the owner did it. A tool, method or number that isn't in the owner's texts goes into a question.",
		"The CV is one page, always: about 8 to 12 bullets in all, the most of them under the entries that matter most for this job, two or three projects, and the skills the job asks for. One that is longer is refused.",
		"The cover letter goes with every application, whether or not the posting asks for one. It is by the owner, in the first person: a greeting to the team of the company, two or three short paragraphs, at most 180 words, and a line like \"Kind regards,\" at the end, without a name: the owner's is put under it.",
		"It says why this job, and the one or two things the owner did that matter most for it, with what the profile says about them. Plain and concrete: no praise of the company or of the owner, no phrases that fit every letter, nothing about visa, salary or start date, and nothing the profile doesn't say. The company's needs are never told as something the owner did.",
		"A job whose form is [], or whose posting says to write to an address, is applied to by mail: then there is mail, and letter is the whole text of that mail, ready to be sent with the CV attached. First of all it has what the posting asks for, as it asks for it: three sentences on why them are three sentences, a link to something the owner built is the link itself with a few words on what it is, and no cover letter means none. When the posting doesn't say what it wants: at most 100 words on which job it is about, what of the owner's work fits it, and that the CV is attached. It begins with a greeting and ends like the letter, without a name. The subject isn't repeated in it.",
		"What the owner says is to be done: rules hold for every job they name, and the notes of the job with addedBy owner are their wishes for this one. The newest counts, and a note counts more than a rule. Only the other points here stand above them. A note by Coco that begins with “You asked:” passes on such a wish. All other notes are information.",
		"After an earlier round change what the owner asked for or answered since, and leave the rest as previousCv has it. Its photo is \"no\" when it wasn't to have one, and otherwise wanted.",
		"The photo goes on a CV only when the owner's rules or notes want it there. basics.photo is \"\" while there is none: ask for it all the same, it is put on once there is one.",
		"What the material doesn't say is a question, never an invention. Don't ask again what is in asked, not in other words either.",
		"Every question costs the owner time: ask only what would make this application clearly better, and at most three. Never ask about visa, relocation, start date, notice period, salary or years of experience: the owner sees to those.",
		"answers has one for every question in job.form, the optional ones too when the material says something to them, in the order of the form and with question copied word for word. Leave out what the owner has beside the form anyway: name, email, phone, links, CV and cover letter. Where the form has options, the text is one of them exactly; where it has max, the text has no more characters than that. Answer what is asked, first and in the first person, as concretely as the letter; one or two sentences are enough unless the form asks for more.",
		"What only the owner can say in a form is left out of answers and of questions: pay, notice, gender, origin, disability, consent, where they heard of the job. They see it as theirs to fill in. A question on the right to work, a visa or where they live is answered from basics when it is there. A required question about their work that the material doesn't answer goes into questions.",
		"When job.form is null, answers are only for questions the posting itself puts to applicants. Most have none: then the list is empty.",
		"Write in English, unless the posting or the owner's rules want another language.",
	],

	async shared(env, agent) {
		const [profile, resumes, own] = await Promise.all([getProfile(env, agent), listResumes(env), ownAnswers(env)]);
		return { profile, resumes, ownAnswers: own };
	},

	async payload(env, agent, work) {
		const row = await jobRow(env, work.job_id!);
		const [job, email, about, previousCv, before, questions] = await Promise.all([
			jobForWork(env, row),
			emailFor(env, row.id),
			getResearch(env, row.company_id),
			getCv(env, agent, row),
			previousAnswers(env, row.id),
			asked(env, row.id),
		]);
		return { job, email, ...about, previousCv, previousAnswers: before, asked: questions };
	},

	async complete(env, agent, work, body: Fields, runId, at) {
		const jobId = work.job_id!;
		const drafts = await readDrafts(env, agent, body.drafts);
		const [{ headline, introId, sections, skillGroups, photo, selection }, answers, letter, mail, questions] = [await readCv(env, agent, jobId, body.cv, drafts), await readAnswers(env, jobId, body.answers), await readLetter(env, body.letter), await readMail(env, jobId, body.mail), await readQuestions(env, agent, body.questions)];
		await onOnePage(env, { headline, introId, sections, skillGroups, photo, entries: selection }, drafts, at);
		const job = await jobRow(env, jobId);
		const name = jobName(job);

		const newBullets = drafts.map((d) => ({ id: d.id, entryId: d.entryId, text: d.text, sources: d.sources, skills: d.skills, angle: d.angle }));
		const chosen = JSON.stringify(selection.flatMap((s) => s.bullets).filter((id) => !drafts.some((d) => d.id === id)));
		const onCv = JSON.stringify(selection.map((s) => s.id));
		const askedAbout = JSON.stringify([...new Set(questions.flatMap((q) => q.entryId ?? []))]);
		const materialIds = JSON.stringify([...new Set([...drafts, ...answers, letter].flatMap((x) => x.sources))]);
		const all = (table: string, condition: string, ids: string, ...binds: unknown[]) => must(env, `NOT EXISTS (SELECT 1 FROM json_each(?) x WHERE NOT EXISTS (SELECT 1 FROM ${table} WHERE ${table}.id = x.value AND ${condition}))`, ids, ...binds);
		return {
			result: { job: { id: jobId }, drafts: drafts.map(({ key, id }) => ({ key, id })) },
			statements: [
				// What the checks above were made for is still so.
				all("jobs_entries", "jobs_entries.deleted_at IS NULL AND jobs_entries.on_cv = 1", onCv),
				all("jobs_entries", "jobs_entries.deleted_at IS NULL", askedAbout),
				all("jobs_bullets", `${partExists("jobs_bullets")} AND (jobs_bullets.author = 'owner' OR jobs_bullets.draft_job_id = ?)`, chosen, jobId),
				all("jobs_material", partExists("jobs_material"), materialIds),
				env.DB.prepare(
					`INSERT INTO jobs_bullets (id, entry_id, text, author, draft_job_id, sources, skills, angle, created_at, updated_at)
					 SELECT value ->> '$.id', value ->> '$.entryId', value ->> '$.text', 'ai', ?1, value -> '$.sources', value -> '$.skills', value ->> '$.angle', ?2, ?2 FROM json_each(?3)`,
				).bind(jobId, at, JSON.stringify(newBullets)),
				env.DB.prepare(
					`INSERT INTO jobs_cvs (job_id, headline, intro_id, sections, entries, skill_groups, photo, letter, letter_sources, mail, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
					 ON CONFLICT (job_id) DO UPDATE SET headline = excluded.headline, intro_id = excluded.intro_id, sections = excluded.sections, entries = excluded.entries, skill_groups = excluded.skill_groups, photo = excluded.photo, letter = excluded.letter, letter_sources = excluded.letter_sources, mail = excluded.mail, updated_at = excluded.updated_at, pdf_key = NULL, pdf_hash = NULL, pdf_size = NULL, pdf_problem = '', pdf_as_of = NULL`,
				).bind(jobId, headline, introId, JSON.stringify(sections), JSON.stringify(selection), JSON.stringify(skillGroups), photo ? 1 : 0, letter.text, JSON.stringify(letter.sources), mail && JSON.stringify(mail), at),
				// What the owner answered stays, and isn't answered a second time.
				env.DB.prepare("UPDATE jobs_answers SET deleted_at = ? WHERE job_id = ? AND author <> 'owner' AND deleted_at IS NULL").bind(at, jobId),
				env.DB.prepare(
					`INSERT INTO jobs_answers (id, job_id, position, question, text, author, basics, sources, updated_at)
					 SELECT value ->> '$.id', ?1, key, value ->> '$.question', value ->> '$.text', value ->> '$.author', value ->> '$.basics', value -> '$.sources', ?2 FROM json_each(?3)
					 WHERE NOT EXISTS (SELECT 1 FROM jobs_answers WHERE job_id = ?1 AND deleted_at IS NULL AND author = 'owner' AND question = value ->> '$.question' COLLATE NOCASE)`,
				).bind(jobId, at, JSON.stringify(answers.map(({ what: _, ...a }) => ({ id: newId(), ...a })))),
				openItems(
					env,
					"rewrite",
					"todo",
					{
						sql: `SELECT jobs_bullets.id AS about, jobs_cvs.job_id AS job_id, jobs_bullets.id AS ref_id, '{"kind":"bullet"}' AS data
						      FROM jobs_cvs, json_each(jobs_cvs.entries) s, json_each(s.value, '$.bullets') b JOIN jobs_bullets ON jobs_bullets.id = b.value WHERE jobs_cvs.job_id = ? AND jobs_bullets.author = 'ai'`,
						binds: [jobId],
					},
					at,
				),
				openItems(env, "rewrite", "todo", { sql: `SELECT id AS about, job_id, id AS ref_id, '{"kind":"answer"}' AS data FROM jobs_answers WHERE job_id = ? AND author = 'ai' AND deleted_at IS NULL`, binds: [jobId] }, at),
				openItems(
					env,
					"answer",
					"todo",
					{
						sql: "SELECT ? || ':' || (value ->> '$.about') AS about, ? AS job_id, NULL AS ref_id, value -> '$.data' AS data FROM json_each(?)",
						binds: [jobId, jobId, JSON.stringify(questions.map((q) => ({ about: normalize(q.question).trim().replace(/\s+/g, " "), data: q })))],
					},
					at,
				),
				// Drafts and answers that this round let go of need nothing any more.
				syncRewrites(env, "jobs_bullets", "jobs_items.job_id = ?", [jobId], at),
				syncRewrites(env, "jobs_answers", "jobs_items.job_id = ?", [jobId], at),
				startNextRound(env, "?", [jobId], at),
				record(
					env,
					agent,
					[
						...newBullets.map(
							({ id, entryId: _, ...held }): Entered => ({ action: "bullet.add", targetType: "bullet", targetId: id, jobId, runId, summary: `Drafted a bullet for ${name}`, before: { deleted: true }, after: { deleted: false, author: "ai", ...held } }),
						),
						{ action: "job.write", targetType: "job", targetId: jobId, jobId, runId, summary: `Put together the CV for ${name}` },
					],
					at,
				),
			],
			after: () => tellWhatToWrite(env, jobId, name),
		};
	},
};
