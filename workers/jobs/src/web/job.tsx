// The page of a job: everything known about it, and everything the owner can do with it.
import {
	Act, Actions, addressOf, Area, Avatar, Away, backTo, Beside, Button, Callout, Card, Copyable, Empty, Facts, Fold, Form, FormEnd, Group, hostOf, isWebAddress, Line, Marked, Menu, MenuLink, Options, PageHead, Pill, Pills, Prose, Row, Rows, Section, TabLinks, textOf, useRefused, View, zoneOf, type HeadProps, type Way,
} from "@coco/web-ui/pages";
import { useContext } from "hono/jsx";
import { cvFile } from "../jobs/application";
import { updateJob } from "../jobs/edit";
import { deleteJobs } from "../jobs/deleting";
import { FACTS, jobRow, type Fact, type JobRow } from "../jobs/facts";
import { deleteNote, updateNote } from "../jobs/notes";
import { addPerson, deletePerson, PERSON_FIELDS, updatePerson } from "../jobs/people";
import { BEFORE_SENDING, SENT, setStatus, type Status } from "../jobs/status";
import { say } from "../jobs/talk";
import { getJob, type Job } from "../jobs/view";
import { HttpError, newId, NO_FILES, now } from "../lib";
import type { Fields } from "../target";
import { ActivityList } from "./activity";
import { date } from "../validation";
import { bothDates, dayIso, momentOn } from "./dates";
import { Contacts, CvLink, FormAnswers, ItemCard } from "./item";
import { changeStatus, jobsPage, whereIn } from "./jobs";
import { StatusPill, VerdictPill, When } from "./pieces";
import { Assisted, onPost, show, type Ctx, type Web } from "./view";
import { byWhom, canBringBack, canSkip, filterOf, jobFacts, JOB_STATUSES, jobTitle, priorityName, researchParts, sizeText, statusesFor, statusFor, statusReason } from "./words";

/** The facts of a job but its address and posting, which come first where a job is added and last where it is changed. */
export function FactFields({ job }: { job?: Job }) {
	// Without an assistant only what a person would write down themselves; what is there already can still be changed.
	const assisted = useContext(Assisted);
	const more = assisted || !!(job?.language || job?.visa);
	const posted = assisted || !!job?.postedOn;
	return (
	<>
		<Line name="title" label="Title" value={job?.title} maxlength={300} />
		<Line name="company" label="Company" value={job?.company} maxlength={200} />
		<Beside>
			<Line name="location" label="Location" value={job?.location} maxlength={300} />
			<Line name="salary" label="Salary" value={job?.salary} maxlength={500} />
		</Beside>
		{more && (
			<Beside>
				<Line name="language" label="Language" value={job?.language} maxlength={200} />
				<Line name="visa" label="Visa" value={job?.visa} maxlength={1000} />
			</Beside>
		)}
		<Beside>
			{posted && <Line name="postedOn" label="Posted" type="date" value={job?.postedOn} hint={job?.postedOn && bothDates(job.postedOn)} />}
			<Line name="deadline" label="Apply until" type="date" value={job?.deadline} hint={job?.deadline && bothDates(job.deadline)} />
		</Beside>
	</>
	);
}

/** The facts in a form, as the API takes them. */
export function factsIn(form: FormData): Fields {
	const read = (name: Fact) => {
		const typed = name === "url" ? addressOf(textOf(form, name)) : textOf(form, name).trim();
		return typed || (["url", "postedOn", "deadline"].includes(name) ? null : "");
	};
	return Object.fromEntries(FACTS.filter((name) => form.has(name)).map((name) => [name, read(name)]));
}

const answerBy = { ai: "Drafted by AI, not accepted by you yet", basics: "Filled in from your profile" };

/** What was picked for this application, with the file, the address and the page that go with it. */
function Resume({ job, files }: { job: Job; files: boolean }) {
	const { cv, submittedAt } = job;
	const sent = submittedAt !== null;
	if (!cv) return <Empty>{sent ? "No resume was made here for this job." : "There is no resume for this job yet. Once the company is researched, an agent picks what fits it from your profile."}</Empty>;
	return (
		<>
			<Section title={sent ? "The resume you sent" : "The resume for this job"}>
				<Card class="pad">
					{cv.pdf ? (
						<CvLink jobId={job.id} about={sizeText(cv.pdf.size)} />
					) : (
						<Callout tone="yellow" icon="file">
							{sent ? "No file was sent from here." : !files ? `${NO_FILES}.` : cv.pdfLater?.says}
						</Callout>
					)}
					<Facts
						facts={[
							...(cv.headline ? [{ label: "Title", value: cv.headline }] : []),
							...(cv.email ? [{ label: "Email on it", value: cv.email, icon: "mail" as const }] : []),
							...(cv.photo !== "no" && !sent ? [{ label: "Photo", value: cv.photo === "yes" ? "Your photo is on it" : <>It should have your photo: <a href="/profile/basics#photo">add one</a></>, icon: "user" as const }] : []),
							...(cv.website ? [{ label: "Website on it", value: <Away href={cv.website} />, icon: "globe" as const }] : []),
						]}
					/>
					{sent && <p class="muted">What was sent is the file. Below is your profile as it is now.</p>}
				</Card>
			</Section>
			{cv.letter && (
				<Section title={cv.mail ? "The email" : "Cover letter"}>
					<Card class="pad">
						{cv.mail && <Facts facts={[{ label: "To", value: cv.mail.to || "The address wasn't found. Look in the ad", icon: "mail" }, { label: "Subject", value: cv.mail.subject }]} />}
						<Copyable text={cv.letter} />
						<p class="muted">{cv.letter.length} characters</p>
					</Card>
				</Section>
			)}
			{cv.intro && (
				<Section title="Introduction">
					<Card class="pad">
						<Prose>
							<Marked>{cv.intro.text}</Marked>
						</Prose>
					</Card>
				</Section>
			)}
			{cv.entries.length > 0 && (
				<Section title="From your profile">
					<Rows>
						{cv.entries.map((e) => (
							<Row title={<a href={`/profile/entries/${e.id}`}>{e.heading}</a>}>
								{e.bullets.length > 0 && (
									<ul>
										{e.bullets.map((b) => (
											<li>
												<Marked>{b.text}</Marked> {b.author === "ai" && <Pill tone="yellow">Draft</Pill>}
											</li>
										))}
									</ul>
								)}
							</Row>
						))}
					</Rows>
				</Section>
			)}
			{cv.skillGroups.length > 0 && (
				<Section title="Skills">
					<Card class="pad">
						<Facts facts={cv.skillGroups.map((g) => ({ label: g.name, value: g.items.map((s) => s.name).join(", ") }))} />
					</Card>
				</Section>
			)}
		</>
	);
}

const Answers = ({ job }: { job: Job }) =>
	job.answers.length ? (
		<Section title={job.submittedAt !== null ? "The answers you sent" : "Answers for the form"}>
			<Card class="pad">
				<FormAnswers answers={job.answers.map((a) => ({ ...a, note: a.author === "owner" ? undefined : answerBy[a.author] }))} />
			</Card>
		</Section>
	) : null;

/** What was said about this job: by the owner, to Coco, who acts on it and answers here; and by the agents. */
function Talk({ job }: { job: Job }) {
	const action = `/jobs/${job.id}/notes`;
	const assisted = useContext(Assisted);
	return (
		<>
			<Section title={assisted ? "Talk to Coco" : "Notes"}>
				{job.notes.map((n) => (
					<Card class="pad">
						<div class="muted">
							{(assisted || n.addedBy !== "owner") && `${byWhom(n.addedBy)}, `}<When at={n.createdAt} />
						</div>
						<Prose>{n.text}</Prose>
						{n.waiting && <p class="muted">Coco reads this within a minute or two. Open the page again for the answer.</p>}
						<Actions>
							<Button href={`${action}/${n.id}`} icon="edit">
								Change
							</Button>
							<Act action={`${action}/${n.id}/delete`} label="Delete" icon="trash" />
						</Actions>
					</Card>
				))}
				{!job.notes.length && <p class="muted">{assisted ? "Say what should be different on this resume or in an answer, what holds for every job like this one, or ask something. Coco does it and answers here." : "What you want to remember about this job."}</p>}
			</Section>
			<Form action={action} card>
				<input type="hidden" name="id" value={newId()} />
				<Area name="text" label={assisted ? "Your message" : "A new note"} rows={4} required />
				<Button kind="primary" icon={assisted ? "send" : "plus"}>
					{assisted ? "Send" : "Add the note"}
				</Button>
			</Form>
		</>
	);
}

/** What the owner can do with the job as it is now: the next step first, the rest beside it. */
function JobButtons({ job }: { job: Job }) {
	const { path } = useContext(View);
	const change = `/jobs/${job.id}/status`;
	const edit = `/jobs/${job.id}/edit`;
	const assisted = useContext(Assisted);
	if (!assisted)
		return (
			<Actions>
				{["found", "shortlisted", "preparing", "ready"].includes(job.status) && <Act action={`/jobs/${job.id}/submitted`} label="I applied" kind="primary" icon="check" />}
				{canBringBack(job) && <Act action={change} fields={{ to: "found" }} label="Bring back" icon="undo" />}
				{isWebAddress(job.url) && (
					<Button href={job.url} away icon="away">
						Open on {hostOf(job.url)}
					</Button>
				)}
				<Button href={change} icon="flag">
					Change status
				</Button>
				<Button href={edit} icon="edit">
					Edit
				</Button>
			</Actions>
		);
	return (
		<Actions>
			{job.status === "found" && job.needsDetails && (
				<Button href={edit} kind="primary" icon="edit">
					Fill in the details
				</Button>
			)}
			{job.status === "ready" && <Act action={`/jobs/${job.id}/submitted`} label="I submitted it" kind="primary" icon="check" />}
			{canBringBack(job) && <Act action={change} fields={{ to: "found" }} label="Bring back" icon="undo" />}
			{isWebAddress(job.url) && (
				<Button href={job.url} away icon="away">
					Open on {hostOf(job.url)}
				</Button>
			)}
			{canSkip(job) && (
				<Menu label="Skip" icon="skip">
					<form method="post" action={change}>
						<input type="hidden" name="to" value="skipped" />
						<input type="hidden" name="back" value={path} />
						<Line name="reason" label="Reason, if you like" maxlength={1000} />
						<Button kind="primary">Skip it</Button>
					</form>
				</Menu>
			)}
			<Menu label="More" icon="more">
				<MenuLink href={edit} icon="edit">
					Change the facts
				</MenuLink>
				<MenuLink href={change} icon="flag">
					Change status
				</MenuLink>
				<MenuLink href={`/jobs/${job.id}/talk`} icon="note">
					Talk to Coco
				</MenuLink>
			</Menu>
		</Actions>
	);
}

/** The parts of its page. */
export type JobPart = "job" | "resume" | "talk";
const PARTS: readonly (readonly [JobPart, string])[] = [
	["job", "Job"],
	["resume", "Resume"],
	["talk", "Talk to Coco"],
];
/** Without an assistant there are notes in place of the talk, and a resume only when one was made before. */
const partsOf = (job: Job, assisted: boolean): typeof PARTS => (assisted ? PARTS : PARTS.filter(([id]) => id !== "resume" || job.cv).map(([id, label]) => [id, id === "talk" ? "Notes" : label] as const));

/** Everything about a job. `level` of its heading: 2 beside a list that has its own. */

/** `at`: where a part of it is. */
export function JobView({ job, files, names, level, back, part, at }: { job: Job; files: boolean; names: Map<string, string>; level: 1 | 2; back: Way; part: JobPart; at: (part: JobPart) => string }) {
	const assisted = useContext(Assisted);
	const reason = statusReason(job);
	return (
		<>
			<PageHead
				title={jobTitle(job)}
				level={level}
				back={back}
				lead={<Avatar name={job.company || jobTitle(job)} size="l" />}
				about={job.company}
			>
				<Pills>
					<StatusPill j={job} />
					{assisted && job.verdict && <VerdictPill verdict={job.verdict} />}
					{assisted && job.priority && <Pill>{priorityName(job.priority)}</Pill>}
					{reason && <span>{reason}</span>}
				</Pills>
				<Callout icon="flag" title="Next step">
					{job.nextStep}
				</Callout>
				<JobButtons job={job} />
			</PageHead>

			<TabLinks label="About this job" tabs={partsOf(job, assisted).map(([id, label]) => ({ label, href: at(id), current: id === part }))} />
			{part === "resume" ? <Resume job={job} files={files} /> : part === "talk" ? <Talk job={job} /> : <About job={job} names={names} />}
		</>
	);
}

/** All of it but the resume and what was said. */
function About({ job, names }: { job: Job; names: Map<string, string> }) {
	const { research } = job;
	const assisted = useContext(Assisted);
	return (
		<>
			{!!job.items?.length && (
				<Section title="Waiting for you" count={job.items.length}>
					{job.items.map((item) => (
						<ItemCard item={item} job={false} />
					))}
				</Section>
			)}

			<Section title="At a glance">
				<Card class="pad">
					<Facts
						facts={[
							...jobFacts(job),
							...(job.submittedAt ? [{ label: assisted ? "Submitted" : "Applied", value: <When at={job.submittedAt} />, icon: "send" as const }] : []),
							...(job.followUpAt ? [{ label: "Follow up", value: <When at={job.followUpAt} />, icon: "clock" as const }] : []),
						]}
					/>
					{job.posting ? (
						<Fold label="The text of the ad" icon="file">
							<div class="quote">
								<Prose>{job.posting}</Prose>
							</div>
						</Fold>
					) : (
						assisted && <p class="muted">The text of the ad isn't known yet.</p>
					)}
					{job.url && (
						<p class="muted">
							<Away href={job.url} />
						</p>
					)}
				</Card>
			</Section>

			{assisted && job.verdict && (
				<Section title="Verdict">
					<Card class="pad">
						<Pills>
							<VerdictPill verdict={job.verdict} />
							{job.verdictLine && <b>{job.verdictLine}</b>}
						</Pills>
						<ul>
							{job.reasons.map((r) => (
								<li>{r}</li>
							))}
						</ul>
					</Card>
				</Section>
			)}

			<Answers job={job} />

			{research && (
				<Section title="The company">
					<Card class="pad">
						<Facts long facts={researchParts(research)} />
						<p class="muted">
							Researched <When at={research.researchedAt} />
						</p>
					</Card>
				</Section>
			)}
			<Section title="People">
				{job.contacts.length > 0 && <Contacts contacts={job.contacts.map((p) => (p.own ? { ...p, href: `/jobs/${job.id}/people/${p.id}` } : p))} />}
				{research?.contactsNote && <p class="muted">{research.contactsNote}</p>}
				<Actions>
					<Button href={`/jobs/${job.id}/people/new`} icon="plus">
						Add a person
					</Button>
				</Actions>
			</Section>

			{(assisted || job.foundBy !== "owner") && <Section title="Where it came from">
				<Card class="pad">
					<Facts
						facts={[
							{ label: "Found by", value: byWhom(job.foundBy), icon: job.foundBy === "owner" ? "user" : "robot" },
							{ label: "Found", value: <When at={job.createdAt} />, icon: "clock" },
							...(job.source ? [{ label: "Seen at", value: job.source, icon: "globe" as const }] : []),
							...(job.run ? [{ label: "In the run", value: <a href={`/control/runs/${job.run.id}`}>{job.run.purpose}</a>, icon: "retry" as const }] : []),
						]}
					/>
				</Card>
			</Section>}

			{!!job.activity?.length && (
				<Section title="What happened" action={<a href={`/control/activity?job=${job.id}`}>All of it</a>}>
					<ActivityList rows={job.activity} names={names} level={3} />
				</Section>
			)}
			{!assisted && (
				<Actions>
					<Act action={`/jobs/${job.id}/delete`} label="Delete this job" kind="danger" icon="trash" />
				</Actions>
			)}
		</>
	);
}

const readJob = async (c: Ctx, id: string): Promise<Job> => getJob(c.env, c.var.owner, await jobRow(c.env, id));

export async function jobPage(c: Ctx, id = c.req.param("id")!, part: JobPart = "job"): Promise<Response> {
	const job = await readJob(c, id);
	return jobsPage(c, whereIn(c, filterOf(c.var.assisted, { status: job.status, begun: !!job.cv })), job, part);
}

/** The page above the ones about one job. */
const toJob = (job: Job, part = ""): HeadProps => ({ back: { href: `/jobs/${job.id}${part}`, label: jobTitle(job) } });

async function statusPage(c: Ctx): Promise<Response> {
	const job = await readJob(c, c.req.param("id")!);
	const path = `/jobs/${job.id}/status`;
	return show(
		c,
		{ title: "Change status", path, section: "jobs", head: toJob(job) },
		<Form action={path} back>
			<Group title="Status" about={c.var.assisted ? "Set it as it is. What you or an agent did for the job so far stays." : "How far it is."}>
				<Options name="status" label="Status" hideLabel value={[statusFor(c.var.assisted, job.status).id]} options={statusesFor(c.var.assisted)} />
			</Group>
			<Group title="Why" about={c.var.assisted ? "It is shown with the status, and the agents read it." : "It is shown with the status."}>
				<Line name="reason" label="Reason, if you like" maxlength={1000} />
			</Group>
			<FormEnd save="Change status" cancel={`/jobs/${job.id}`} />
		</Form>,
	);
}

/** It was sent, as far as its status says. */
const canSetDays = (job: { status: Status }) => ![...BEFORE_SENDING, "skipped"].includes(job.status as never);

/** The days of the application that were changed in the form, as the API takes them. */
function daysIn(form: FormData, job: JobRow, zone: string): Fields {
	const day = (name: string, was: number | null, at: (iso: string) => number): Fields => {
		const iso = textOf(form, name);
		return !form.has(name) || iso === (was === null ? "" : dayIso(was, zone)) ? {} : { [name]: iso ? at(date(iso, name)) : null };
	};
	return {
		...day("submittedAt", job.submitted_at, (iso) => (iso === dayIso(now(), zone) ? now() : momentOn(iso, 12, zone))),
		...day("followUpAt", job.follow_up_at, (iso) => momentOn(iso, 9, zone)),
	};
}

async function personPage(c: Ctx): Promise<Response> {
	const { id, person } = c.req.param() as { id: string; person: string };
	const job = await readJob(c, id);
	const p = job.contacts.find((x) => x.own && x.id === person);
	if (!p && person !== "new") throw new HttpError(404, "No such person");
	const path = `/jobs/${id}/people/${person}`;
	return show(
		c,
		{ title: p ? "Person" : "Add a person", path, section: "jobs", head: toJob(job) },
		<>
			<Form action={path} card>
				{!p && <input type="hidden" name="id" value={newId()} />}
				<Line name="name" label="Name" value={p?.name} maxlength={200} required />
				<Line name="role" label="What they do there" value={p?.role} maxlength={300} />
				<Line name="link" label="Email, phone or web address" value={p?.link} maxlength={500} />
				<Area name="facts" label="About them" value={p?.facts} rows={5} />
				<FormEnd save="Save" cancel={`/jobs/${id}`} />
			</Form>
			{p && (
				<Actions>
					<Act action={`${path}/delete`} label="Remove this person" kind="danger" icon="trash" />
				</Actions>
			)}
		</>,
	);
}

async function editPage(c: Ctx): Promise<Response> {
	const job = await readJob(c, c.req.param("id")!);
	const zone = zoneOf(c);
	const path = `/jobs/${job.id}/edit`;
	return show(
		c,
		{ title: "The facts", path, section: "jobs", head: toJob(job) },
		<Form action={path}>
			<Group title="The job" about={c.var.assisted ? "What was found out about it. Correct it here and everyone works with the right facts." : "What you know about it. Nothing here is needed."}>
				<FactFields job={job} />
			</Group>
			{canSetDays(job) && (
				<Group title="The application" about="When you sent it, and when Today reminds you to ask how it stands.">
					<Beside>
						<Line name="submittedAt" label="Applied on" type="date" value={job.submittedAt === null ? null : dayIso(job.submittedAt, zone)} />
						{SENT.includes(job.status) && <Line name="followUpAt" label="Follow up on" type="date" value={job.followUpAt === null ? null : dayIso(job.followUpAt, zone)} />}
					</Beside>
				</Group>
			)}
			<Group title="The ad" about={c.var.assisted ? "Agents judge the job and write the application by its text." : "Ads disappear. Keep a copy for the interview."}>
				<Line name="url" label="Web address" value={job.url} inputmode="url" />
				<Area name="posting" label="The whole text of the ad" value={job.posting} rows={16} />
			</Group>
			<FormEnd save="Save" cancel={`/jobs/${job.id}`} />
		</Form>,
	);
}

async function notePage(c: Ctx): Promise<Response> {
	const { id, note } = c.req.param() as { id: string; note: string };
	const job = await readJob(c, id);
	const n = job.notes.find((x) => x.id === note);
	if (!n) throw new HttpError(404, "No such note");
	const path = `/jobs/${id}/notes/${note}`;
	return show(
		c,
		{ title: "Note", path, section: "jobs", head: toJob(job, "/talk") },
		<Form action={path} card>
			<Area name="text" label="Note" value={n.text} rows={10} required />
			<FormEnd save="Save the note" cancel={`/jobs/${id}/talk`} />
		</Form>,
	);
}

export function jobPages(web: Web): void {
	const id = (c: Ctx) => c.req.param("id")!;
	/** The page of the job as it was, with the same list beside it. */
	const here = (c: Ctx, form: FormData) => {
		const back = backTo(form.get("back"), "");
		return [`/jobs/${id(c)}`, `/jobs/${id(c)}/resume`, `/jobs/${id(c)}/talk`].includes(back.split("?")[0]) ? back : `/jobs/${id(c)}`;
	};
	web.get("/jobs/:id", (c) => jobPage(c));
	web.get("/jobs/:id/resume", (c) => jobPage(c, id(c), "resume"));
	web.get("/jobs/:id/talk", (c) => jobPage(c, id(c), "talk"));
	web.get("/jobs/:id/cv.pdf", async (c) => cvFile(c.env, await jobRow(c.env, id(c)), c.req.query("save") !== undefined));

	web.get("/jobs/:id/edit", editPage);
	onPost(
		web,
		"/jobs/:id/edit",
		async (c, form) => {
			const { posting, ...facts } = factsIn(form);
			// What was never known may stay so; what was known can't be emptied.
			const job = await jobRow(c.env, id(c));
			const known: Fields = { title: job.title, company: job.company, posting: job.posting_hash };
			const body = Object.fromEntries(Object.entries({ ...facts, posting }).filter(([name, v]) => v !== "" || !(name in known) || known[name]));
			await updateJob(c.env, c.var.owner, id(c), { ...body, ...daysIn(form, job, zoneOf(c)) }, null);
			return { to: `/jobs/${id(c)}`, says: "Saved" };
		},
		editPage,
	);

	web.get("/jobs/:id/status", statusPage);
	onPost(web, "/jobs/:id/status", async (c, form) => {
		const to = JOB_STATUSES.find((s) => s.id === (textOf(form, "to") || textOf(form, "status")))?.id;
		if (!to) throw new HttpError(400, "Choose a status");
		return { to: here(c, form), says: await changeStatus(c, [id(c)], to, textOf(form, "reason"), form.has("to")) };
	});
	onPost(web, "/jobs/:id/submitted", async (c, form) => {
		await setStatus(c.env, c.var.owner, [id(c)], "submitted", "", null);
		return { to: here(c, form), says: c.var.assisted ? "Marked as submitted. In a week Today reminds you to follow up." : "Applied. In a week Today reminds you to follow up." };
	});

	onPost(web, "/jobs/:id/delete", async (c) => {
		await deleteJobs(c.env, c.var.owner, [id(c)]);
		return { to: "/jobs", says: "Deleted" };
	});

	web.get("/jobs/:id/people/:person", personPage);
	onPost(
		web,
		"/jobs/:id/people/:person",
		async (c, form) => {
			const fields = Object.fromEntries(PERSON_FIELDS.map((name) => [name, textOf(form, name).trim()]));
			const person = c.req.param("person")!;
			if (person === "new") await addPerson(c.env, c.var.owner, id(c), { id: textOf(form, "id"), ...fields });
			else await updatePerson(c.env, c.var.owner, person, fields);
			return { to: `/jobs/${id(c)}`, says: "Saved" };
		},
		personPage,
	);
	onPost(web, "/jobs/:id/people/:person/delete", async (c) => {
		await deletePerson(c.env, c.var.owner, c.req.param("person")!);
		return { to: `/jobs/${id(c)}`, says: "Removed" };
	});

	onPost(
		web,
		"/jobs/:id/notes",
		async (c, form) => {
			await say(c.env, c.var.owner, id(c), { id: textOf(form, "id"), text: textOf(form, "text") }, null);
			return { to: `/jobs/${id(c)}/talk`, says: c.var.assisted ? "Sent" : "Note added" };
		},
		(c) => jobPage(c, id(c), "talk"),
	);
	web.get("/jobs/:id/notes/:note", notePage);
	onPost(
		web,
		"/jobs/:id/notes/:note",
		async (c, form) => {
			await updateNote(c.env, c.var.owner, c.req.param("note")!, { text: textOf(form, "text") }, null);
			return { to: `/jobs/${id(c)}/talk`, says: "Note saved" };
		},
		notePage,
	);
	onPost(web, "/jobs/:id/notes/:note/delete", async (c) => {
		await deleteNote(c.env, c.var.owner, c.req.param("note")!, null);
		return { to: `/jobs/${id(c)}/talk`, says: "Note deleted" };
	});
}
