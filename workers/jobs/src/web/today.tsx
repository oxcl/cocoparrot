// Today: all there is to do, and what happened.
import { backTo, Button, Actions, Columns, Card, Empty, Section, textOf, View } from "@coco/web-ui/pages";
import { useContext } from "hono/jsx";
import { now } from "../lib";
import { act, ACTION_NAMES, type ActionName } from "../today/actions";
import { jobRow } from "../jobs/facts";
import { getJob } from "../jobs/view";
import type { Item } from "../today/read";
import { getToday } from "../today/today";
import type { CocoAtWork } from "../work/claims";
import { dayText } from "./dates";
import { Brief, ItemCard, TaskBody, TaskRows } from "./item";
import { jobPage } from "./job";
import { When } from "./pieces";
import { onPost, show, type Ctx, type Web } from "./view";
import { count } from "./words";

/** What was done with an item, by action. What the owner wrote comes from its form. */
const SAYS: Record<ActionName, string> = {
	rewrite: "Saved in your words",
	write: "Saved. Now send it to them",
	accept: "Accepted",
	decline: "Declined",
	drop: "Dropped",
	answer: "Answer saved",
	dismiss: "Marked as not needed",
	done: "Done",
	later: "You are reminded in a week",
	retry: "Started again",
};

const BODY: Partial<Record<ActionName, (form: FormData) => Record<string, unknown>>> = {
	rewrite: (form) => ({ text: textOf(form, "text") }),
	write: (form) => ({ text: textOf(form, "text") }),
	answer: (form) => ({ text: textOf(form, "text") }),
};

const Items = ({ items }: { items: Item[] }) => (
	<>
		{items.map((item) => (
			<ItemCard item={item} />
		))}
	</>
);

const RESTS: Record<string, string> = {
	ai_used_up: "Your AI has reached its limit for now",
	ai_off: "Your AI is turned off in Coco Cloud",
};

/** What Coco is doing meanwhile. */
const AtWork = ({ coco: { doing, left, rests } }: { coco: CocoAtWork }) => (
	<Section title="Coco">
		<Card class="pad">
			{doing.map((what) => (
				<div>{what}</div>
			))}
			{rests ? (
				<div>
					{RESTS[rests.why] ?? "Your AI doesn't answer right now"}. Coco tries again <When at={rests.until} />.
				</div>
			) : (
				!doing.length && !left && <div>Everything is done. New jobs are looked at as soon as they are saved.</div>
			)}
			{left > 0 && <div class="muted">{count(left, "more thing")} to do after that</div>}
		</Card>
	</Section>
);

async function todayPage(c: Ctx): Promise<Response> {
	const { top, todo, updates, coco } = await getToday(c.env, c.var.owner);
	const main = (
		<>
			{top.length > 0 && (
				<Section title="First of all">
					<TaskRows items={top} />
				</Section>
			)}
			<Section title="To do" count={todo.length}>
				{todo.length > 0 && <TaskRows items={todo} />}
				{!todo.length && <Empty>{c.var.assisted ? "Nothing to do. When something needs your words, or an application is ready to send, it will be here." : "Nothing is due. What there is to follow up on or to prepare for will be here."}</Empty>}
			</Section>
			{coco && <AtWork coco={coco} />}
		</>
	);
	return show(
		c,
		{ title: "Today", path: "/", section: "today", main: true, head: { about: <Now />, actions: c.env.AI && <Button href="/chat" icon="robot">Ask Coco</Button> } },
		updates.length ? (
			<Columns
				aside={
					<Section title="Updates" count={updates.length}>
						<Items items={updates} />
					</Section>
				}
			>
				{main}
			</Columns>
		) : (
			main
		),
	);
}

const taskAt = (id: string, next?: string) => `/today/${id}${next ? `?next=${next}` : ""}`;

/**
 * One thing to do, on a page of its own: what the job and the company are, then everything needed to do it. Its address
 * knows what comes after it (`next`), so once it is done the page leads on to that.
 */
async function taskPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id")!;
	const { top, todo } = await getToday(c.env, c.var.owner);
	const all = [...top, ...todo];
	const at = all.findIndex((i) => i.id === id);
	if (at < 0) {
		const next = c.req.query("next");
		return c.redirect(all.some((i) => i.id === next) ? taskAt(next!) : "/", 303);
	}
	const [item, next] = [all[at], all[at + 1]?.id];
	const job = item.job && (await getJob(c.env, c.var.owner, await jobRow(c.env, item.job.id)));
	return show(
		c,
		{ title: item.title, path: taskAt(id, next), section: "today", head: { back: { href: "/", label: "Today" }, about: `${at + 1} of ${all.length}` } },
		<>
			{job && <Brief job={job} />}
			<TaskBody item={item} />
			{next && (
				<Actions>
					<Button href={taskAt(next)} icon="next">
						Skip for now
					</Button>
				</Actions>
			)}
		</>,
	);
}

/** The day it is, in both calendars. */
const Now = () => <>{dayText(now(), useContext(View).zone)}</>;

export function todayPages(web: Web): void {
	web.get("/", todayPage);
	web.get("/today/:id", taskPage);
	for (const name of ACTION_NAMES) {
		onPost(
			web,
			`/today/:id/${name}`,
			async (c, form) => {
				await act(c.env, c.var.owner, c.req.param("id")!, name, BODY[name]?.(form) ?? {});
				return { to: backTo(form.get("back"), "/"), says: SAYS[name] };
			},
			// Its form is on a page of its own and on the one of its job.
			BODY[name] &&
				((c) => {
					const job = /^\/jobs\/([0-9a-f-]{36})(?:\?|$)/.exec(String(c.get("typed")!.values.get("back")))?.[1];
					return job ? jobPage(c, job) : taskPage(c);
				}),
		);
	}
}
