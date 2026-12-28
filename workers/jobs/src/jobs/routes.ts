import { isOwner, type Caller, type Owner } from "../caller";
import { deleteRun, idOf, made, readWrite, type Route } from "../router";
import { list, moment, oneOf, text, uuid } from "../validation";
import { HttpError } from "../lib";
import { cvFile } from "./application";
import { deleteJobs } from "./deleting";
import { readSentAt, setPriority, updateJob } from "./edit";
import { FACTS, jobRow, type JobRow } from "./facts";
import { FORM_MEANS } from "./form";
import { deleteNote, updateNote } from "./notes";
import { addPerson, deletePerson, PERSON_FIELDS, updatePerson } from "./people";
import { MOVE_FIELDS, moveJob } from "./move";
import { say } from "./talk";
import { SAVE_FIELDS, saveJob } from "./save";
import { setStatus, STATUSES } from "./status";
import { FILTERS, getJob, listJobs, toSummary } from "./view";
import type { AppEnv } from "../lib";

/** The whole job for whoever may open it; an agent that only adds jobs learns what the list says about it. */
const saved = (env: AppEnv, caller: Caller, job: JobRow) => (isOwner(caller) || caller.rights.has("manage") ? getJob(env, caller, job) : toSummary(job));

function readIds(v: unknown): string[] {
	const ids = [...new Set(list(v, "ids", 100, uuid))];
	if (!ids.length) throw new HttpError(400, "ids is empty: name at least one job");
	return ids;
}

export const jobRoutes: Route[] = [
	{
		method: "GET",
		path: "/jobs",
		access: ["work", "manage"],
		tool: "list_jobs",
		query: ["filter", "q", "cursor"],
		guide: `Every job there is, 50 a page. ?filter=${Object.keys(FILTERS).join(", ")}: active (when left out) is what can still be applied to, highest priority first; of these, running has those with an application, written or sent, and collected the others; submitted has interviews and offers too, closed the rejected ones; these and all are newest first. ?q= finds jobs that have all its words in title, company, location or address. ?cursor= is the \`next\` of the page before. Answers { jobs: [{ id, title, company, location, salary, status, statusReason, verdict, verdictLine, priority, postedOn, createdAt, submittedAt, interviewed, url, needsDetails }], next, counts }; interviewed: the application got as far as an interview, whatever came of it; counts: how many q finds under each filter`,
		handle: async (c) => c.json(await listJobs(c.env, { filter: c.req.query("filter"), q: c.req.query("q"), cursor: c.req.query("cursor") })),
	},
	{
		method: "POST",
		path: "/jobs",
		access: ["search"],
		tool: "save_job",
		guide:
			"Saves a job. Always send url, company, title, location, source (where you found it) and posting (the full text of the ad, not a summary). postedOn and deadline are dates like 2026-09-30. What you don't know is the word unknown, never a guess. Open the application form too and always send what it asks for as form, so that the answers can be prepared. Answers { job, duplicate }: duplicate true means that it was there already and nothing was added",
		takes: SAVE_FIELDS,
		alsoTakes: { form: FORM_MEANS },
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			const { job, created, duplicate } = await saveJob(c.env, c.var.caller, body, runId);
			return c.json({ job: await saved(c.env, c.var.caller, job), duplicate }, created ? 201 : 200);
		},
	},
	{
		method: "GET",
		path: "/jobs/:id",
		access: ["work", "manage"],
		tool: "read_job",
		guide: "Everything about a job: posting, verdict, notes, research, contacts, CV, form answers",
		handle: async (c) => c.json(await getJob(c.env, c.var.caller, await jobRow(c.env, idOf(c)))),
	},
	{
		method: "PUT",
		path: "/jobs/:id",
		access: ["manage"],
		tool: "change_job",
		guide: "Changes the facts of a job; send only the fields that change",
		takes: FACTS,
		ownerTakes: ["submittedAt", "followUpAt"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateJob(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "PUT",
		path: "/jobs/:id/form",
		access: ["search"],
		tool: "save_form",
		guide: "Saves what the application form of a job asks for, for a job that is there already without it. Its answers are then prepared",
		takes: ["form"],
		alsoTakes: { form: FORM_MEANS },
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			if (body.form === undefined || body.form === null) throw new HttpError(400, "form is missing: the list of its fields, or the word unknown");
			await updateJob(c.env, c.var.caller, idOf(c), { form: body.form }, runId);
			return c.json(toSummary(await jobRow(c.env, idOf(c))));
		},
	},
	{
		method: "PUT",
		path: "/jobs/:id/priority",
		access: ["work", "manage"],
		tool: "set_priority",
		guide: "Moves an active job up or down. priority: 1 (last) to 5 (first). Answers { id, priority }",
		takes: ["priority"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await setPriority(c.env, c.var.caller, idOf(c), body.priority, runId));
		},
	},
	{
		method: "POST",
		path: "/jobs/status",
		access: ["manage"],
		tool: "set_status",
		guide: `Sets the status of up to 100 jobs, or of none when one of them can't have it. status: ${STATUSES.filter((s) => s !== "submitted").join(", ")}; reason is needed for skipped. Only the owner submits, and a job that was submitted can only become interview, offer, rejected or closed. Answers { changed }`,
		takes: ["ids", "status", "reason"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			const reason = text(body.reason, "reason", 1000);
			return c.json({ changed: await setStatus(c.env, c.var.caller, readIds(body.ids), oneOf(body.status, "status", STATUSES), reason, runId) });
		},
	},
	{
		method: "POST",
		path: "/jobs/:id/submitted",
		access: "owner",
		takes: ["submittedAt", "followUpAt"],
		handle: async (c) => {
			const { id } = await jobRow(c.env, idOf(c));
			const { submittedAt, followUpAt } = (await readWrite(c)).body;
			await setStatus(c.env, c.var.caller, [id], "submitted", "", null, {
				sentAt: submittedAt === undefined ? undefined : readSentAt(submittedAt),
				followUpAt: followUpAt === undefined || followUpAt === null ? followUpAt : moment(followUpAt, "followUpAt"),
			});
			return c.json({ ok: true });
		},
	},
	{
		method: "POST",
		path: "/jobs/delete",
		access: "owner",
		takes: ["ids"],
		handle: async (c) => {
			await deleteJobs(c.env, c.var.caller as Owner, readIds((await readWrite(c)).body.ids));
			return c.json({ ok: true });
		},
	},
	{
		method: "POST",
		path: "/jobs/:id/people",
		access: "owner",
		takes: ["id", ...PERSON_FIELDS],
		handle: async (c) => made(c, await addPerson(c.env, c.var.caller as Owner, idOf(c), (await readWrite(c)).body)),
	},
	{
		method: "PUT",
		path: "/people/:id",
		access: "owner",
		takes: PERSON_FIELDS,
		handle: async (c) => c.json(await updatePerson(c.env, c.var.caller as Owner, idOf(c), (await readWrite(c)).body)),
	},
	{
		method: "DELETE",
		path: "/people/:id",
		access: "owner",
		handle: async (c) => {
			await deletePerson(c.env, c.var.caller as Owner, idOf(c));
			return c.json({ ok: true });
		},
	},
	{
		method: "POST",
		path: "/jobs/move",
		access: "owner",
		takes: MOVE_FIELDS,
		handle: async (c) => {
			await moveJob(c.env, c.var.caller as Owner, (await readWrite(c)).body);
			return c.json({ ok: true });
		},
	},
	{ method: "GET", path: "/jobs/:id/cv.pdf", access: "owner", handle: async (c) => cvFile(c.env, await jobRow(c.env, idOf(c))) },

	{
		method: "POST",
		path: "/jobs/:id/notes",
		access: "any",
		tool: "add_note",
		guide: "Adds a note to a job, for the owner and for whoever works on it next. The same text again adds nothing",
		takes: ["text"],
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await say(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "PUT",
		path: "/notes/:id",
		access: ["manage"],
		tool: "change_note",
		guide: "Changes a note of yours",
		takes: ["text"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateNote(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/notes/:id",
		access: ["manage"],
		tool: "delete_note",
		guide: "Deletes a note of yours",
		handle: async (c) => {
			await deleteNote(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},
];
