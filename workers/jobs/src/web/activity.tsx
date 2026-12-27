// The history, comfortable to read: day by day, each change with what it was before and after, and Undo.
import {
	Act, Avatar, Away, backTo, Button, Callout, Card, Changes, Chips, Day, Empty, Facts, Fold, IconTile, leaveNote, Meta, pathOf, Pill, Pills, Prose, readForm, Row, Rows, Section, textOf, toneOf, View,
} from "@coco/web-ui/pages";
import { useContext } from "hono/jsx";
import { listActivity, type Activity } from "../activity";
import { HttpError } from "../lib";
import { listEntries } from "../profile/entries";
import { entryTitle } from "../profile/entry-data";
import { getRun } from "../runs";
import { undo } from "../undo";
import { clockText, dayText } from "./dates";
import { When } from "./pieces";
import { show, ui, undoButton, type Ctx, type Web } from "./view";
import { ACTIVITY_FILTERS, byWhom, count, fieldChanges } from "./words";

/** What entries are called, for a history that names them by id. */
export const entryNames = async (c: Ctx): Promise<Map<string, string>> => new Map((await listEntries(c.env, c.var.owner)).map((e) => [e.id, entryTitle(e.type, e.data)]));

/** Who did it: the owner, an agent, or Coco Jobs. */
const Doer = ({ actor }: { actor: string }) =>
	actor === "owner" ? <IconTile name="user" /> : actor === "system" ? <IconTile name="settings" tone="neutral" /> : <IconTile name="robot" tone={toneOf(actor)} />;

function Change({ row, names }: { row: Activity; names: Map<string, string> }) {
	const { zone, path } = useContext(View);
	const here = path.split("?")[0];
	const fields = fieldChanges(row, zone, (id) => names.get(id));
	return (
		<Row
			lead={<Doer actor={row.actor} />}
			title={row.summary}
			end={row.canUndo && <Act action="/undo" fields={{ ids: String(row.id) }} label={row.action.endsWith(".undo") ? "Redo" : "Undo"} icon={row.action.endsWith(".undo") ? "retry" : "undo"} />}
		>
			<Meta>
				<time datetime={new Date(row.at).toISOString()}>{clockText(row.at, zone)}</time>
				<span>{byWhom(row.actor)}</span>
				{row.jobId && here !== `/jobs/${row.jobId}` && <a href={`/jobs/${row.jobId}`}>The job</a>}
				{row.runId && here !== `/control/runs/${row.runId}` && <a href={`/control/runs/${row.runId}`}>The run</a>}
			</Meta>
			{(row.kind === "error" || row.undoneAt) && (
				<Pills>
					{row.kind === "error" && (
						<Pill tone="red" icon="alert">
							Error
						</Pill>
					)}
					{row.undoneAt && <Pill icon="undo">Undone</Pill>}
				</Pills>
			)}
			{fields.length > 0 && (
				<Fold label="What changed">
					<Changes fields={fields} />
				</Fold>
			)}
		</Row>
	);
}

/** Day by day. `level` of the days' headings. */
export function ActivityList({ rows, names, level = 2 }: { rows: readonly Activity[]; names: Map<string, string>; level?: 2 | 3 }) {
	const { zone } = useContext(View);
	return (
		<>
			{[...Map.groupBy(rows, (r) => dayText(r.at, zone))].map(([day, changes]) => (
				<Day title={day} level={level}>
					<Rows>
						{changes.map((row) => (
							<Change row={row} names={names} />
						))}
					</Rows>
				</Day>
			))}
		</>
	);
}

async function activityPage(c: Ctx): Promise<Response> {
	const { filter = "all", job, run, before } = c.req.query();
	const [{ activity, next }, names] = await Promise.all([listActivity(c.env, c.var.owner, { filter, job, run, before }), entryNames(c)]);
	const at = (over: Record<string, string>) => `/control/activity?${new URLSearchParams({ filter, ...(job && { job }), ...(run && { run }), ...over })}`;
	return show(
		c,
		{ title: "Activity", path: pathOf(c), section: "control", part: "activity", head: { about: c.var.assisted ? "Everything you and the agents did. Most of it can be undone." : "Everything you did. Most of it can be undone." } },
		<>
			{c.var.assisted && <Chips label="Which activity" chips={ACTIVITY_FILTERS.map(([id, label]) => ({ label, href: at({ filter: id }), current: id === filter }))} />}
			{(job || run) && (
				<Callout icon={job ? "briefcase" : "robot"}>
					Only what is about one {job ? "job" : "run"}. <a href="/control/activity">Show everything</a>
				</Callout>
			)}
			{activity.length ? <ActivityList rows={activity} names={names} /> : <Empty>{filter === "all" ? c.var.assisted ? "What you and the agents do will be here." : "What you do will be here." : "Nothing of this kind."}</Empty>}
			{next !== null && (
				<p class="more">
					<Button href={at({ before: String(next) })}>Older</Button>
				</p>
			)}
		</>,
	);
}

async function runPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id")!;
	const run = await getRun(c.env, id);
	const [{ activity }, names] = await Promise.all([listActivity(c.env, c.var.owner, { run: id }), entryNames(c)]);
	return show(
		c,
		{
			title: run.purpose,
			path: `/control/runs/${id}`,
			section: "control",
			part: "activity",
			head: { back: { href: "/control/activity?filter=runs", label: "Activity" }, lead: <IconTile name="robot" tone={toneOf(run.agent)} size="l" />, about: `A run of ${run.agent}` },
		},
		<>
			<Card class="pad">
				<Facts
					facts={[
						{ label: "Started", value: <When at={run.openedAt} />, icon: "clock" },
						{ label: "Finished", value: run.closedAt ? <When at={run.closedAt} /> : "It is still open", icon: "flag" },
						{ label: "Its name for the run", value: run.key, icon: "note" },
						...(run.closedAt
							? [
									{ label: "Looked at", value: count(run.looked!, "job"), icon: "search" as const },
									{ label: "Found", value: count(run.found!, "job"), icon: "briefcase" as const },
								]
							: []),
					]}
				/>
			</Card>
			{run.problems && (
				<Callout tone="yellow" icon="alert" title="Problems">
					<Prose>{run.problems}</Prose>
				</Callout>
			)}
			{!!run.skipped?.length && (
				<Section title="What it passed over" count={run.skipped.length}>
					<Rows>
						{run.skipped.map((s) => (
							<Row lead={<Avatar name={s.company || s.title} />} title={s.title}>
								{s.company && <div>{s.company}</div>}
								<div>{s.reason}</div>
								{s.url && (
									<div>
										<Away href={s.url} />
									</div>
								)}
							</Row>
						))}
					</Rows>
				</Section>
			)}
			{activity.length > 0 && (
				<Section title="What it did" action={<a href={`/control/activity?run=${id}`}>All of it</a>}>
					<ActivityList rows={activity} names={names} level={3} />
				</Section>
			)}
		</>,
	);
}

export function activityPages(web: Web): void {
	web.get("/control/activity", activityPage);
	web.get("/control/runs/:id", runPage);

	/** Undoes one change, or all that one press of a button made, the newest first. */
	web.post("/undo", async (c) => {
		const form = await readForm(c);
		const ids = textOf(form, "ids").split(",").filter((id) => /^\d{1,15}$/.test(id)).map(Number).reverse();
		// Made last: a response made before the note is left doesn't carry it.
		const back = () => c.redirect(backTo(form.get("back"), "/control/activity"), 303);
		const { owner } = c.var;
		let redo = false;
		try {
			for (const id of ids) redo = (await undo(c.env, owner, id)).action.endsWith(".undo");
		} catch (err) {
			if (!(err instanceof HttpError)) throw err;
			leaveNote(c, { text: owner.changes.length ? `${owner.changes.length} of ${ids.length} undone. ${err.message}` : err.message, error: true, button: undoButton(owner.changes, true) });
			return back();
		}
		leaveNote(c, { text: redo ? "Undone" : "Done again", button: undoButton(owner.changes, redo) });
		return back();
	});
}
