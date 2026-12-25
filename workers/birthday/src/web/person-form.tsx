// Adding and editing a person. "One more date" and "Remove" send the form too, and it is drawn again with everything that
// was typed, so all of it works without a script.
import { Area, Button, ChipChoice, Beside, Choice, Form, FormEnd, Group, Line, lineOf, Options, Revealed, ShowAgain, textOf, type AnswerGroup } from "@coco/web-ui/pages";
import { CALENDARS, isCalendar, monthName, validMonthDay, type Calendar } from "@coco/calendar";
import { HttpError } from "../lib";
import { createPerson, getPerson, KINDS, MAX_EVENTS, parsePerson, replacePerson, type EventKind, type Person, type PersonEvent, type PersonInput } from "../people";
import { KIND_NAMES } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";
import { whereOf } from "./where";

/** The fields of a date, each with the number of the date after its name. */
const FIELDS = ["kind", "label", "day", "month", "year"] as const;

/** How many dates the form had. */
function datesIn(form: FormData): number {
	let n = 0;
	while (n < MAX_EVENTS && form.has(`kind${n}`)) n++;
	return n;
}

/** What a button of the form other than Save asks for, `add` or `remove-2`, as the form it makes. */
function changed(form: FormData, ask: string): FormData {
	const next = new FormData();
	for (const [name, value] of form) if (name !== "do" && !/\d$/.test(name)) next.append(name, value);
	const removed = /^remove-(\d+)$/.exec(ask)?.[1];
	const kept = Array.from({ length: datesIn(form) }, (_, i) => i).filter((i) => String(i) !== removed);
	kept.forEach((from, to) => {
		for (const field of FIELDS) next.append(`${field}${to}`, textOf(form, `${field}${from}`));
	});
	if ((ask === "add" || !kept.length) && kept.length < MAX_EVENTS) next.append(`kind${kept.length}`, "birthday");
	return next;
}

/** Digits as people type them, Persian ones included; NaN for anything else, null for nothing. */
function number(s: string): number | null {
	const plain = s.trim().replace(/[۰-۹]/g, (d) => String(d.charCodeAt(0) - 0x06f0)).replace(/[٠-٩]/g, (d) => String(d.charCodeAt(0) - 0x0660));
	return plain === "" ? null : /^\d+$/.test(plain) ? Number(plain) : NaN;
}

/** What the form doesn't show and must not lose. */
type Kept = Pick<PersonInput, "contactKey" | "presents">;

/** The person in the form. Everything that is wrong is said at once, each with the date it is about. */
function personIn(form: FormData, kept: Kept): PersonInput {
	const wrong: string[] = [];
	const name = lineOf(form, "name");
	if (!name) wrong.push("Give the person a name.");
	const total = datesIn(form);
	const events = Array.from({ length: total }, (_, i) => i).flatMap((i) => {
		const [label, dayText, monthText, yearText] = [lineOf(form, `label${i}`), textOf(form, `day${i}`), textOf(form, `month${i}`), textOf(form, `year${i}`)];
		// A date that was added and left empty is no mistake.
		if (!label && !dayText && !monthText && !yearText) return [];
		const kind = textOf(form, `kind${i}`) as EventKind;
		const [calendar, monthNumber] = monthText.split("-");
		const [day, month, year] = [number(dayText), number(monthNumber ?? ""), number(yearText)];
		const said = wrong.length;
		const say = (what: string) => wrong.push(total > 1 && wrong.length === said ? `Date ${i + 1}: ${what}` : what);
		if (kind === "other" && !label) say("Say what this date is.");
		if (!month || !isCalendar(calendar)) say("Choose a month.");
		if (!day) say("Give a day.");
		else if (month && isCalendar(calendar) && !validMonthDay(calendar, month, day)) say(`${monthName(calendar, month)} has no day ${day}.`);
		if (Number.isNaN(year) || year === 0) say("That is not a year.");
		return [{ kind, label, calendar, month, day, year }];
	});
	if (!events.length) wrong.push("Add a day and a month.");
	if (wrong.length) throw new HttpError(400, wrong.join(" "));
	return parsePerson({ name, starred: form.get("starred") === "1", ...kept, notes: textOf(form, "notes"), events });
}

const CALENDAR_NAMES: Record<Calendar, string> = { gregorian: "Gregorian", jalali: "Shamsi" };
/** The months of both calendars: choosing one chooses its calendar. */
const MONTHS: readonly AnswerGroup[] = CALENDARS.map((cal) => ({
	group: CALENDAR_NAMES[cal],
	options: Array.from({ length: 12 }, (_, i) => [`${cal}-${i + 1}`, cal === "jalali" ? `${monthName(cal, i + 1)} · ${monthName(cal, i + 1, "fa")}` : monthName(cal, i + 1)] as const),
}));

const DateFields = ({ i, only, event, action }: { i: number; only: boolean; event?: PersonEvent; action: string }) => (
	<Group title={only ? "Date" : `Date ${i + 1}`} id={`date-${i + 1}`} about={i === 0 ? "In the calendar you know it in: the other one is shown beside it. With the year, reminders tell the age." : undefined}>
		<ChipChoice name={`kind${i}`} label="Occasion" value={[event?.kind ?? "birthday"]} options={KINDS.map((k) => [k, KIND_NAMES[k]] as const)} reveals="other" />
		<Revealed>
			<Line name={`label${i}`} label="What it is" value={event?.label} maxlength={60} placeholder="Passport renewal" wraps />
		</Revealed>
		<Beside>
			<Line name={`day${i}`} label="Day" value={event && String(event.day)} inputmode="numeric" maxlength={2} />
			<Choice name={`month${i}`} label="Month" value={event ? `${event.calendar}-${event.month}` : ""} options={[["", "Choose"], ...MONTHS]} />
			<Line name={`year${i}`} label="Year" value={event?.year ? String(event.year) : ""} inputmode="numeric" maxlength={4} placeholder="Optional" />
		</Beside>
		{!only && (
			<Button name="do" value={`remove-${i}`} icon="trash" formaction={`${action}#dates`} formnovalidate>
				Remove this date
			</Button>
		)}
	</Group>
);

async function formPage(c: Ctx, person?: Person): Promise<Response> {
	const typed = c.get("typed");
	const n = typed ? Math.max(1, datesIn(typed.values)) : (person?.events.length ?? 1);
	const action = person ? `/people/${person.id}/edit` : "/people/new";
	const back = person ? { href: `/people/${person.id}`, label: person.name } : { href: "/", label: "Upcoming" };
	return show(
		c,
		{ title: person ? "Edit person" : "Add person", path: action, section: "home", head: { back } },
		<Form action={action}>
			{/* Return in a field presses the first button of a form: that must be Save. */}
			<button class="unseen" tabindex={-1} aria-hidden="true"></button>
			<Group title="Person" about={person?.contactKey ? "Linked to a contact on your phone." : undefined}>
				<Line name="name" label="Name" value={person?.name} maxlength={100} required wraps autofocus={!person && !typed} />
				<Options name="starred" label="Star" hideLabel many value={(person ? person.starred : whereOf(c).starred) ? ["1"] : []} options={[{ id: "1", label: "Starred", meaning: "Remind me a few days ahead too, not only on the day." }]} />
			</Group>
			<div id="dates">
				{Array.from({ length: n }, (_, i) => (
					<DateFields i={i} only={n === 1} event={typed ? undefined : person?.events[i]} action={action} />
				))}
			</div>
			{n < MAX_EVENTS && (
				<Group title="Another date" about="An anniversary, a passport to renew, anything that comes back every year.">
					<Button name="do" value="add" icon="plus" formaction={`${action}#date-${n + 1}`} formnovalidate>
						Add another date
					</Button>
				</Group>
			)}
			<Group title="Notes" about="How you met, what they like, anything worth remembering.">
				<Area name="notes" label="Notes" value={person?.notes} rows={4} />
			</Group>
			<FormEnd save="Save" cancel={back.href} />
		</Form>,
	);
}

export function personFormPages(web: Web): void {
	/** The person in the form, unless a button asked for something else than saving. */
	const read = (form: FormData, kept: Kept) => {
		const ask = textOf(form, "do");
		if (ask) throw new ShowAgain(changed(form, ask));
		return personIn(form, kept);
	};

	web.get("/people/new", (c) => formPage(c));
	onPost(
		web,
		"/people/new",
		async (c, form) => {
			const { id } = await createPerson(c.env, uid(c), read(form, { contactKey: null, presents: [] }));
			return { to: `/people/${id}`, says: "Added" };
		},
		(c) => formPage(c),
	);

	const edit = async (c: Ctx) => formPage(c, await getPerson(c.env, uid(c), c.req.param("id")!));
	web.get("/people/:id/edit", edit);
	onPost(
		web,
		"/people/:id/edit",
		async (c, form) => {
			const { id, contactKey, presents } = await getPerson(c.env, uid(c), c.req.param("id")!);
			await replacePerson(c.env, uid(c), id, read(form, { contactKey, presents }));
			return { to: `/people/${id}`, says: "Saved" };
		},
		edit,
	);
}
