// Today: what to do now, at most five things at a time, and what happened.
import { Act, backTo, Columns, Empty, Section, textOf, View } from "@coco/web-ui/pages";
import { useContext } from "hono/jsx";
import { now } from "../lib";
import { act, ACTION_NAMES, type ActionName } from "../today/actions";
import type { Item } from "../today/read";
import { getToday } from "../today/today";
import { dayText } from "./dates";
import { ItemCard } from "./item";
import { jobPage } from "./job";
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

async function todayPage(c: Ctx): Promise<Response> {
	const { top, todo, remaining, updates } = await getToday(c.env, c.var.owner);
	const main = (
		<>
			{top.length > 0 && (
				<Section title="First of all">
					<Items items={top} />
				</Section>
			)}
			<Section title="To do">
				<Items items={todo} />
				{!todo.length && remaining > 0 && (
					<Empty action={<Act action="/today/more" label={remaining === 1 ? "The last one" : `${Math.min(5, remaining)} more`} kind="primary" />}>
						These are done. {count(remaining, "more thing waits", "more things wait")}.
					</Empty>
				)}
				{!todo.length && !remaining && <Empty>{c.var.assisted ? "Nothing to do. When an agent needs your words, or an application is ready to send, it will be here." : "Nothing is due. What there is to follow up on or to prepare for will be here."}</Empty>}
				{todo.length > 0 && remaining > 0 && <p class="muted">{count(remaining, "more")} after these.</p>}
			</Section>
		</>
	);
	return show(
		c,
		{ title: "Today", path: "/", section: "today", main: true, head: { about: <Now /> } },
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

/** The day it is, in both calendars. */
const Now = () => <>{dayText(now(), useContext(View).zone)}</>;

export function todayPages(web: Web): void {
	web.get("/", todayPage);
	web.post("/today/more", async (c) => {
		await getToday(c.env, c.var.owner, true);
		return c.redirect("/", 303);
	});
	for (const name of ACTION_NAMES) {
		onPost(
			web,
			`/today/:id/${name}`,
			async (c, form) => {
				await act(c.env, c.var.owner, c.req.param("id")!, name, BODY[name]?.(form) ?? {});
				return { to: backTo(form.get("back"), "/"), says: SAYS[name] };
			},
			// Its form is on Today and on the page of its job.
			BODY[name] &&
				((c) => {
					const job = /^\/jobs\/([0-9a-f-]{36})(?:\?|$)/.exec(String(c.get("typed")!.values.get("back")))?.[1];
					return job ? jobPage(c, job) : todayPage(c);
				}),
		);
	}
}
