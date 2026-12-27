// The Jobs tab: the lists, with the open job beside them where there is room, changing several at once, and adding one.
import {
	Area, backTo, Button, Choice, Empty, Fold, Form, FormEnd, Group, Line, ListHead, pathOf, PickItem, PickList, Pill, Pills, SelectionAction, SelectionBar, SelectionMenu, Split, TabLinks, textOf, textsOf, View, type HeadProps,
} from "@coco/web-ui/pages";
import { useContext, type Child } from "hono/jsx";
import { deleteJobs } from "../jobs/deleting";
import { jobRow } from "../jobs/facts";
import { saveJob } from "../jobs/save";
import { setStatus, type Status } from "../jobs/status";
import { getJob, listJobs, toSummary, type Job, type JobSummary } from "../jobs/view";
import { HttpError, newId, now } from "../lib";
import { entryNames } from "./activity";
import { postedText } from "./dates";
import { FactFields, factsIn, JobView, type JobPart } from "./job";
import { StatusPill, VerdictPill } from "./pieces";
import { Assisted, onPost, show, ui, type Ctx, type Web } from "./view";
import { canBringBack, canSkip, count, filtersFor, firstFilter, JOB_STATUSES, jobTitle, known, priorityName, statusesFor, statusFor, statusReason } from "./words";

const NOTHING: Record<string, string> = {
	running: "No applications yet. A job is here from the moment its application is written until it comes to an end.",
	collected: "Nothing is waiting. The jobs that agents find, and the ones you add, are here until their application is written.",
	submitted: "No applications sent yet.",
	skipped: "No skipped jobs. The ones you or an agent decide against will be here, with the reason.",
	closed: "Nothing here yet. Rejected and closed jobs will be.",
};

const NOTHING_SAVED: Record<string, string> = { ...NOTHING, active: "No saved jobs. Add one you may apply for, or have applied for.", skipped: "No skipped jobs." };

/** Title and posting date on the first line, then everything else, each on lines of its own and never cut. */
function JobItem({ j, href, ticked, open }: { j: JobSummary; href: string; ticked: boolean; open?: "page" | "beside" }) {
	const { zone } = useContext(View);
	const assisted = useContext(Assisted);
	const reason = statusReason(j);
	return (
		<PickItem
			id={j.id}
			href={href}
			title={jobTitle(j)}
			about={j.company || jobTitle(j)}
			ticked={ticked}
			open={open}
			time={
				j.postedOn && (
					<time datetime={j.postedOn}>
						{postedText(j.postedOn, now(), zone).map((d) => (
							<span>{d}</span>
						))}
					</time>
				)
			}
		>
			{j.company && <span>{j.company}</span>}
			{j.location && <span class="muted">{known("Location", j.location)}</span>}
			{j.salary && <span class="muted">{known("Salary", j.salary)}</span>}
			<Pills>
				<StatusPill j={j} />
				{assisted && j.verdict && <VerdictPill verdict={j.verdict} />}
				{assisted && j.priority && <Pill>{priorityName(j.priority)}</Pill>}
			</Pills>
			{assisted && (j.verdictLine || j.status === "found") && <span class="muted">{j.verdictLine || (j.needsDetails ? "An agent finds out the missing details" : "Not judged yet")}</span>}
			{reason && <span class="muted">{reason}</span>}
		</PickItem>
	);
}

/** What to do with the ticked jobs. */
function JobActions(at: { back: string; all: string; clear: string }) {
	if (!useContext(Assisted))
		return (
			<SelectionBar action="/jobs/change" {...at}>
				<SelectionMenu icon="flag" label="Status">
					<Choice name="status" label="Status" options={statusesFor(false).map((s) => [s.id, s.label] as const)} />
					<Button kind="primary" name="to" value="chosen">
						Change status
					</Button>
				</SelectionMenu>
				<SelectionAction icon="trash" label="Delete" name="to" value="deleted" />
			</SelectionBar>
		);
	return (
	<SelectionBar action="/jobs/change" {...at}>
		<SelectionMenu icon="skip" label="Skip">
			<Line name="skipReason" label="Reason, if you like" />
			<Button kind="primary" name="to" value="skipped">
				Skip
			</Button>
		</SelectionMenu>
		<SelectionAction icon="undo" label="Bring back" name="to" value="found" />
		<SelectionMenu icon="more" label="More">
			<Button name="to" value="closed">
				Close
			</Button>
			<hr />
			<Choice name="status" label="Change status" options={JOB_STATUSES.map((s) => [s.id, s.label] as const)} />
			<Line name="reason" label="Reason, if you like" />
			<Button kind="primary" name="to" value="chosen">
				Change status
			</Button>
		</SelectionMenu>
	</SelectionBar>
	);
}

/** Which list is shown, and which part of it. An open job keeps it in its address, so that the list beside it stays the same. */
export interface Where {
	filter: string;
	q?: string;
	cursor?: string;
}
export const whereIn = (c: Ctx, filter: string): Where => ({ filter: c.req.query("filter") ?? filter, q: c.req.query("q"), cursor: c.req.query("cursor") });
const search = (where: Where, more: Record<string, string> = {}) => new URLSearchParams(Object.entries({ ...where, ...more }).filter((e): e is [string, string] => !!e[1])).toString();
const listAt = (where: Where, more?: Record<string, string>) => {
	const params = search(where, more);
	return params ? `/jobs?${params}` : "/jobs";
};
const partPath = (id: string, part: JobPart) => `/jobs/${id}${part === "job" ? "" : `/${part}`}`;
const jobAt = (id: string, where: Where, part: JobPart = "job") => `${partPath(id, part)}?${search(where)}`;

/**
 * The page of the list, or of one job in it: `job` is the open one. The list of a page without one shows its first job
 * beside it where there is room.
 */
export async function jobsPage(c: Ctx, where: Where, job?: Job, part: JobPart = "job"): Promise<Response> {
	const { filter, q = "" } = where;
	const [{ jobs, next, counts }, names] = await Promise.all([listJobs(c.env, where), entryNames(c)]);
	const beside = job ?? (jobs[0] && (await getJob(c.env, c.var.owner, await jobRow(c.env, jobs[0].id))));
	const all = c.req.query("all") !== undefined;
	const list = (
		<>
			<ListHead title="Jobs" level={job ? 2 : 1}>
				<TabLinks label="Which jobs" tabs={filtersFor(c.var.assisted, counts).map(([id, label]) => ({ label, count: counts[id as keyof typeof counts], href: listAt({ filter: id, q }), current: id === filter }))} />
			</ListHead>
			{!jobs.length && <Empty>{q ? `Nothing here has “${q}” in its title, company, location or address.` : (c.var.assisted ? NOTHING : NOTHING_SAVED)[filter]}</Empty>}
			<PickList>
				{jobs.map((j) => (
					<JobItem j={j} href={jobAt(j.id, where)} ticked={all} open={j.id === beside?.id ? (job ? "page" : "beside") : undefined} />
				))}
			</PickList>
			{next && (
				<p class="more">
					<Button href={listAt({ ...where, cursor: next })}>Older jobs</Button>
				</p>
			)}
			{jobs.length > 0 && <JobActions back={job ? jobAt(job.id, where) : pathOf(c)} all={job ? `${jobAt(job.id, where)}&all=1` : listAt(where, { all: "1" })} clear={job ? jobAt(job.id, where) : listAt(where)} />}
		</>
	);
	return show(
		c,
		{
			title: job ? jobTitle(job) : "Jobs",
			path: job ? partPath(job.id, part) : pathOf(c),
			section: "jobs",
			head: false,
			full: true,
			main: !job,
			...(!job && { search: { value: q, fields: { filter } } }),
		},
		<Split list={list} open={!!job}>
			{beside && (
				<At path={jobAt(beside.id, where, part)}>
					<JobView files={!!c.env.FILES} job={beside} names={names} level={job ? 1 : 2} back={{ href: listAt(where), label: "Jobs" }} part={part} at={(p) => jobAt(beside.id, where, p)} />
				</At>
			)}
		</Split>,
	);
}

/** What a job beside the list does comes back to the job, not to the list. */
function At({ path, children }: { path: string; children: Child }) {
	const view = useContext(View);
	return <View.Provider value={{ ...view, path: view.path.startsWith("/jobs/") ? view.path : path }}>{children}</View.Provider>;
}

/** The quick changes: which jobs each is for, as on the phone. A status chosen by name is set as it is. */
const QUICK: Partial<Record<Status, { fits: (j: JobSummary) => boolean; only: string; done: string }>> = {
	skipped: { fits: canSkip, only: "Only jobs that weren't sent can be skipped", done: "Skipped" },
	found: { fits: canBringBack, only: "Only skipped, rejected and closed jobs can be brought back", done: "Brought back" },
};

/** Changes the jobs the quick change is for and says how many it wasn't for. */
export async function changeStatus(c: Ctx, ids: readonly string[], to: Status, reason: string, quick: boolean): Promise<string> {
	if (!ids.length) throw new HttpError(400, "No job is selected");
	const about = quick ? QUICK[to] : undefined;
	const jobs = about ? (await Promise.all(ids.map((id) => jobRow(c.env, id)))).map(toSummary) : [];
	const fit = about ? jobs.filter(about.fits).map((j) => j.id) : ids;
	if (!fit.length) throw new HttpError(409, about!.only);
	const changed = await setStatus(c.env, c.var.owner, fit, to, reason, null);
	const done = about?.done ?? `Now ${statusFor(c.var.assisted, to).label.toLowerCase()}`;
	const left = ids.length - fit.length;
	return `${ids.length > 1 ? `${done}: ${count(changed, "job")}` : done}${left ? `. ${left} not changed: ${about!.only.toLowerCase()}` : ""}`;
}

const TO_JOBS: HeadProps = { back: { href: "/jobs", label: "Jobs" } };

async function newPage(c: Ctx): Promise<Response> {
	const more = c.get("typed") !== undefined;
	return show(
		c,
		{ title: "Add a job", path: "/jobs/new", section: "jobs", head: TO_JOBS },
		<Form action="/jobs/new">
			<input type="hidden" name="id" value={newId()} />
			{!c.var.assisted && (
				<Group title="The job" about="A title or a company is enough. Everything else can wait.">
					<FactFields />
				</Group>
			)}
			<Group title="The ad" about={c.var.assisted ? "Give the link to the job, or paste the whole text of its ad, or both. An agent finds out the rest and judges it." : "Ads disappear. Keep a copy for the interview."}>
				<Line name="url" label="Link" placeholder="https://" inputmode="url" />
				<Area name="posting" label="The text of the ad" rows={12} />
			</Group>
			{c.var.assisted && (
			<Group title="What you know already" about="Leave out what you don't know.">
				<Fold label="Title, company and more" open={more}>
					<FactFields />
					<Line name="source" label="Where you saw it" maxlength={200} />
				</Fold>
			</Group>
			)}
			<FormEnd save="Add the job" icon="plus" cancel="/jobs" />
		</Form>,
	);
}

export function jobListPages(web: Web): void {
	web.get("/jobs", (c) => jobsPage(c, whereIn(c, firstFilter(c.var.assisted))));
	web.get("/jobs/new", newPage);

	onPost(
		web,
		"/jobs/new",
		async (c, form) => {
			const facts = Object.fromEntries(Object.entries({ ...factsIn(form), source: textOf(form, "source") }).filter(([, v]) => v));
			const { job, duplicate } = await saveJob(c.env, c.var.owner, { id: textOf(form, "id"), ...facts }, null);
			return { to: `/jobs/${job.id}`, says: duplicate ? "This job was there already" : c.var.assisted ? "Added. An agent judges it next." : "Added" };
		},
		newPage,
	);

	onPost(web, "/jobs/change", async (c, form) => {
		const to = textOf(form, "to");
		if (to === "deleted") {
			const ids = textsOf(form, "ids");
			if (!ids.length) throw new HttpError(400, "No job is selected");
			await deleteJobs(c.env, c.var.owner, ids);
			const back = backTo(form.get("back"), "/jobs");
			return { to: ids.some((id) => back.includes(id)) ? "/jobs" : back, says: `${count(ids.length, "job")} deleted` };
		}
		const chosen = to === "chosen";
		const status = JOB_STATUSES.find((s) => s.id === (chosen ? textOf(form, "status") : to))?.id;
		if (!status) throw new HttpError(400, "Choose a status");
		const says = await changeStatus(c, textsOf(form, "ids"), status, textOf(form, chosen ? "reason" : status === "skipped" ? "skipReason" : ""), !chosen);
		return { to: backTo(form.get("back"), "/jobs"), says };
	});
}
