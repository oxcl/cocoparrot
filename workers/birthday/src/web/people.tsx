// The people: the list, and the one that is open beside it.
import {
	Act, Actions, Avatar, backTo, Button, Callout, Card, CardHead, DateLeaf, DateLeaves, Empty, Form, IconTile, Line as TextLine, lineOf, ListHead, Menu, PageHead, pathOf, PickGroup, PickItem, Prose, Row, Rows, Section, SelectionAction, SelectionBar, SelectionMenu, Split, textOf, textsOf, Toggle, type HeadProps, type IconName, type Tone,
} from "@coco/web-ui/pages";
import { convert, monthName, parseIso, type Calendar } from "@coco/calendar";
import { HttpError } from "../lib";
import { deletePeople, getPerson, MAX_PRESENT, MAX_PRESENTS, presentsFor, setPresents, setStarred, type EventKind } from "../people";
import type { Settings } from "../settings";
import { grouped, inView, loadPeople, type Line, type Upcoming, type UpcomingEvent } from "./people-data";
import { ageText, beganText, describe, hourText, kindText, listText, nextText, plural, weekday, whenText } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";
import { listAt, personAt, whereOf, type Where } from "./where";

const Star = ({ p }: { p: Upcoming }) => <Toggle action={`/people/${p.id}/star`} icon="star" name={`Star ${p.name}`} on={p.starred} fields={(on) => ({ starred: on ? "1" : "" })} />;

const KINDS: Record<EventKind, { icon: IconName; tone: Tone }> = {
	birthday: { icon: "cake", tone: "blue" },
	anniversary: { icon: "heart", tone: "red" },
	death: { icon: "flower", tone: "neutral" },
	other: { icon: "calendar", tone: "yellow" },
};

const KindTile = ({ e }: { e: UpcomingEvent }) => <IconTile name={KINDS[e.kind].icon} tone={KINDS[e.kind].tone} />;

/** One date: whose and how soon, then what it is and the day on lines of their own, never cut. */
const DateItem = ({ line: { p, e }, href, ticked, open }: { line: Line; href: string; ticked: boolean; open?: "page" | "beside" }) => (
	<PickItem id={p.id} href={href} title={p.name} start={<Star p={p} />} about={{ icon: <KindTile e={e} /> }} ticked={ticked} open={open} time={<time datetime={e.next}>{whenText(e.daysAway)}</time>}>
		<span>{describe(e)}</span>
		<span class="muted">{nextText(e)}</span>
		{presentsFor(p, e).map((present) => (
			<span>Present: {present}</span>
		))}
	</PickItem>
);

const PeopleActions = (at: { back: string; all: string; clear: string }) => (
	<SelectionBar action="/people/chosen" {...at}>
		<SelectionAction icon="star" label="Star" name="do" value="star" />
		<SelectionAction icon="skip" label="Unstar" name="do" value="unstar" />
		<SelectionMenu icon="trash" label="Delete">
			<p>Their dates, notes and planned presents go too. This can't be undone.</p>
			<Button kind="danger" name="do" value="delete">
				Delete the selected people
			</Button>
		</SelectionMenu>
	</SelectionBar>
);

/** Nobody to list at all: what to do about it. */
const Nobody = ({ starred }: { starred: boolean }) =>
	starred ? (
		<Empty action={<Button href="/">Show everyone</Button>}>Nobody is starred yet. Star someone to be reminded of them a few days ahead too.</Empty>
	) : (
		<Empty
			action={
				<Button kind="primary" href="/people/new" icon="plus">
					Add person
				</Button>
			}
		>
			Nobody here yet. Add someone and their dates, and Coco Calendar reminds you on your phone.
		</Empty>
	);

/** The page of a list, or of one person in it (`id`). A page without one shows the soonest person beside the list where there is room. */
async function peoplePage(c: Ctx, id?: string): Promise<Response> {
	const data = await loadPeople(c, uid(c));
	const where = whereOf(c);
	const open = id === undefined ? undefined : data.all.find((p) => p.id === id);
	if (id !== undefined && !open) throw new HttpError(404, "There is no such person.");
	const lines = inView(data.all, where);
	const shown = open ?? lines[0]?.p;
	const title = where.starred ? "Starred" : "Upcoming";
	const nobody = !data.all.some((p) => !where.starred || p.starred);
	const here = open ? personAt(open.id, where) : listAt(where);
	const list = (
		<>
			<ListHead title={title} level={open ? 2 : 1} />
			{nobody && <Nobody starred={where.starred} />}
			{!nobody && !lines.length && <Empty action={<Button href={listAt({ ...where, q: "" })}>Show everyone</Button>}>Nobody here matches “{where.q}”.</Empty>}
			{grouped(lines).map((g) => (
				<PickGroup title={g.title} level={open ? 3 : 2}>
					{g.lines.map((line) => (
						<DateItem line={line} href={personAt(line.p.id, where)} ticked={c.req.query("all") !== undefined} open={line.p.id === shown?.id ? (open ? "page" : "beside") : undefined} />
					))}
				</PickGroup>
			))}
			{lines.length > 0 && <PeopleActions back={here} all={open ? personAt(open.id, where, { all: "1" }) : listAt(where, { all: "1" })} clear={here} />}
		</>
	);
	return show(
		c,
		{
			title: open?.name ?? title,
			path: pathOf(c),
			section: where.starred ? "starred" : "home",
			head: false,
			full: true,
			main: !open,
			...(!open && !nobody && { search: { value: where.q } }),
		},
		<Split list={list} open={!!open}>
			{shown && <PersonView p={shown} settings={data.settings} level={open ? 1 : 2} back={{ href: listAt(where), label: title }} />}
		</Split>,
	);
}

/** The day it next falls on, a leaf for each calendar, its own first. */
function Leaves({ e }: { e: UpcomingEvent }) {
	const own = parseIso(e.nextDate)!;
	const other: Calendar = e.calendar === "jalali" ? "gregorian" : "jalali";
	const twin = convert(own, e.calendar, other);
	return (
		<DateLeaves>
			<DateLeaf main day={own.d} month={monthName(e.calendar, own.m)} year={own.y} />
			<DateLeaf day={twin.d} month={monthName(other, twin.m)} year={twin.y} />
		</DateLeaves>
	);
}

/** "Turns 34 on Friday" this week, "Turns 34, on a Friday" later; the card already says when it is today. */
function dayAndAge(e: UpcomingEvent): string | null {
	const age = ageText(e);
	if (e.daysAway === 0) return age;
	const day = e.daysAway < 7 ? `on ${weekday(e.next)}` : `on a ${weekday(e.next)}`;
	if (!age) return day.replace("on", "On");
	return e.daysAway < 7 ? `${age} ${day}` : `${age}, ${day}`;
}

function DateCard({ e, level }: { e: UpcomingEvent; level: 2 | 3 }) {
	const about = dayAndAge(e);
	const began = beganText(e);
	return (
		<Card class="pad">
			<CardHead lead={<KindTile e={e} />} title={whenText(e.daysAway)} level={level} end={<Leaves e={e} />}>
				<div>{kindText(e)}</div>
				{about && <div>{about}</div>}
				{began && <div class="muted">{began}</div>}
			</CardHead>
		</Card>
	);
}

function reminderText(p: Upcoming, s: Settings): string {
	const hours = listText(s.notifyHours.map(hourText));
	const ahead = p.starred && s.daysBefore > 0 ? `${plural(s.daysBefore, "day")} before and on` : "On";
	return `${ahead} the day, at ${hours}.`;
}

/** What is planned for them, and a line to plan one more. Nobody plans a present for someone who passed away. */
function Presents({ p }: { p: Upcoming }) {
	if (!p.presents.length && p.events.some((e) => e.kind === "death")) return null;
	return (
		<Section title="Planned presents">
			{p.presents.length > 0 && (
				<Rows>
					{p.presents.map((present) => (
						<Row lead={<IconTile name="gift" size="s" />} title={present} end={<Act action={`/people/${p.id}/presents/remove`} label="Remove" fields={{ present }} />} />
					))}
				</Rows>
			)}
			{p.presents.length < MAX_PRESENTS && (
				<Form action={`/people/${p.id}/presents`} back card>
					<TextLine name="present" label="What to get them" maxlength={MAX_PRESENT} required wraps />
					<div class="actions">
						<Button icon="plus">Add present</Button>
					</div>
				</Form>
			)}
		</Section>
	);
}

function PersonView({ p, settings, level, back }: { p: Upcoming; settings: Settings; level: 1 | 2; back: HeadProps["back"] }) {
	return (
		<>
			<PageHead title={p.name} level={level} back={back} lead={<Avatar name={p.name} words={2} size="l" />} about={p.contactKey ? "Linked to a contact on your phone" : undefined}>
				<Actions>
					<Star p={p} />
					<Button href={`/people/${p.id}/edit`} icon="edit">
						Edit
					</Button>
					<Menu label="Delete" icon="trash">
						<form method="post" action={`/people/${p.id}/delete`}>
							<p>Delete {p.name}? Their dates, notes and planned presents go too. This can't be undone.</p>
							<Button kind="danger">Delete for good</Button>
						</form>
					</Menu>
				</Actions>
			</PageHead>
			{p.events.map((e) => (
				<DateCard e={e} level={level === 1 ? 2 : 3} />
			))}
			<Presents p={p} />
			{p.notes && (
				<Section title="Notes">
					<Card class="pad">
						<Prose>{p.notes}</Prose>
					</Card>
				</Section>
			)}
			<Section title="Reminders">
				<Callout icon="bell" tone="neutral">
					{reminderText(p, settings)}
					{!p.starred && settings.daysBefore > 0 && <div>With a star, {plural(settings.daysBefore, "day")} ahead too.</div>}
				</Callout>
			</Section>
		</>
	);
}

export function peoplePages(web: Web): void {
	web.on("GET", ["/", "/starred"], (c) => peoplePage(c));
	web.get("/people/:id", (c) => peoplePage(c, c.req.param("id")));

	onPost(web, "/people/:id/star", async (c, form) => {
		const on = form.get("starred") === "1";
		if (!(await setStarred(c.env, uid(c), [c.req.param("id")!], on))) throw new HttpError(404, "There is no such person.");
		return { to: backTo(form.get("back"), "/"), says: on ? "Starred" : "No longer starred" };
	});

	onPost(
		web,
		"/people/:id/presents",
		async (c, form) => {
			const { id, presents } = await getPerson(c.env, uid(c), c.req.param("id")!);
			await setPresents(c.env, uid(c), id, [...presents, lineOf(form, "present")]);
			return { to: backTo(form.get("back"), `/people/${id}`), says: "Present added" };
		},
		(c) => peoplePage(c, c.req.param("id")),
	);

	onPost(web, "/people/:id/presents/remove", async (c, form) => {
		const { id, presents } = await getPerson(c.env, uid(c), c.req.param("id")!);
		const gone = textOf(form, "present");
		await setPresents(c.env, uid(c), id, presents.filter((p) => p !== gone));
		return { to: backTo(form.get("back"), `/people/${id}`), says: "Present removed" };
	});

	onPost(web, "/people/:id/delete", async (c) => {
		if (!(await deletePeople(c.env, uid(c), [c.req.param("id")!]))) throw new HttpError(404, "There is no such person.");
		return { to: "/", says: "Deleted" };
	});

	onPost(web, "/people/chosen", async (c, form) => {
		const ids = textsOf(form, "ids");
		const to = textOf(form, "do");
		if (!ids.length) throw new HttpError(400, "Nobody is selected");
		const back = backTo(form.get("back"), "/");
		if (to === "delete") {
			const says = `Deleted ${people(await deletePeople(c.env, uid(c), ids))}`;
			// The open one may be among them.
			return { to: back.startsWith("/people/") ? "/" : back, says };
		}
		if (to !== "star" && to !== "unstar") throw new HttpError(400, "Choose what to do");
		const n = await setStarred(c.env, uid(c), ids, to === "star");
		return { to: back, says: to === "star" ? `Starred ${people(n)}` : `Removed the star of ${people(n)}` };
	});
}

const people = (n: number) => (n === 1 ? "1 person" : `${n} people`);
