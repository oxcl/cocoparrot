// The form that makes or changes a pill, and what a submitted one means.
import { Area, Beside, Choice, Disc, Fold, Form, FormEnd, Group, Line, Options, Pictures, textOf, textsOf, useRefused } from "@coco/web-ui/pages";
import { HttpError } from "../lib";
import { FORMS, REMINDERS, parsePill, type Form as Kind, type Pill } from "../model";
import { MAX_EVERY_MINUTES, MAX_TIMES, localDateTime, parseSchedule, zonedToEpoch, type Schedule } from "../schedule";
import type { PillInput } from "../service";
import { COLORS, ICONS } from "./pill";
import { capital, num, toLocalInput } from "./text";

/** What one dose of each kind is counted in; the person says it only for `other` (as on the phone, PillForm.kt). */
const UNITS: Record<Kind, string> = { tablet: "tablet", capsule: "capsule", liquid: "ml", drops: "drops", sachet: "sachet", injection: "injection", other: "" };

/** The times to fill in at first; the others are folded away. */
const TIMES_SHOWN = 4;

const number = { type: "number", step: "any", inputmode: "decimal" } as const;
const whole = { type: "number", inputmode: "numeric" } as const;

/** Numbers in a part that can be hidden have no `min` or `max`: a browser refuses to send a form over a field it can't show. pillFromForm checks them. */
export function PillForm({ action, cancel, pill: p, tz }: { action: string; cancel: string; pill: Pill | null; tz: string }) {
	const refused = useRefused(action);
	const calendar = p?.schedule.type === "calendar" ? p.schedule : null;
	const interval = p?.schedule.type === "interval" ? p.schedule : null;
	const hours = !interval || interval.everyMinutes % 60 === 0;
	const times = calendar?.times ?? (interval ? [] : ["08:00"]);
	const time = (i: number) => <Line name={`time${i}`} label={`Time ${i + 1}`} type="time" value={times[i]} />;
	const color = p?.color ?? "#3a7bd5";
	const icon = p?.icon ?? "💊";
	const colors: Record<string, string> = color in COLORS ? COLORS : { ...COLORS, [color]: "Current colour" };
	const icons: Record<string, string> = icon in ICONS ? ICONS : { [icon]: "Current icon", ...ICONS };
	return (
		<Form action={action}>
			<Group title="The pill">
				<Beside>
					<Line name="name" label="Name" value={p?.name} required maxlength={100} placeholder="Vitamin D" />
					<Line name="strength" label="Strength (optional)" value={p?.strength} maxlength={60} placeholder="1000 IU" />
				</Beside>
				<Pictures name="color" label="Colour" value={color} options={Object.entries(colors).map(([id, label]) => ({ id, label, picture: <Disc color={id} /> }))} />
				<Pictures name="icon" label="Icon" value={icon} options={Object.entries(icons).map(([id, label]) => ({ id, label, picture: <Disc color={color}>{id}</Disc> }))} />
			</Group>

			<Group title="One dose">
				<Choice
					name="form"
					label="Kind"
					value={p?.form ?? "tablet"}
					options={FORMS.map((f) => [f, capital(f)] as const)}
					inside={{ of: "other", fields: <Line name="doseUnit" label="What one dose is called" value={p?.form === "other" ? p.doseUnit : ""} maxlength={20} placeholder="puff, patch, scoop…" /> }}
				/>
				<Line name="doseAmount" label="How much each time" value={p ? num(p.doseAmount) : "1"} {...number} min="0.01" required hint="In tablets, ml, drops, or whatever the kind is counted in." />
				<Area name="notes" label="Notes (optional)" value={p?.notes} rows={2} hint="Shown with the reminder, like “after breakfast, with water”." />
			</Group>

			<Group title="When">
				<Options
					name="schedule"
					label="When"
					hideLabel
					value={[interval ? "interval" : "calendar"]}
					options={[
						{
							id: "calendar",
							label: "At set times",
							meaning: "The same times every day, week or month.",
							inside: (
								<>
									<Beside>
										<Line name="every" label="Repeat every" value={String(calendar?.every ?? 1)} {...whole} />
										<Choice name="unit" label="Days, weeks or months" value={calendar?.unit ?? "day"} options={[["day", "Days"], ["week", "Weeks"], ["month", "Months"]]} />
									</Beside>
									<Beside>{Array.from({ length: TIMES_SHOWN }, (_, i) => time(i))}</Beside>
									<Fold label="More times" open={times.length > TIMES_SHOWN || refused}>
										<Beside>{Array.from({ length: MAX_TIMES - TIMES_SHOWN }, (_, i) => time(TIMES_SHOWN + i))}</Beside>
									</Fold>
								</>
							),
						},
						{
							id: "interval",
							label: "Every few hours",
							meaning: "A fixed time between doses, day and night.",
							inside: (
								<>
									<Beside>
										<Line name="intEvery" label="Time between doses" value={interval ? String(hours ? interval.everyMinutes / 60 : interval.everyMinutes) : "8"} {...whole} />
										<Choice name="intUnit" label="Hours or minutes" value={hours ? "hours" : "minutes"} options={[["hours", "Hours"], ["minutes", "Minutes"]]} />
									</Beside>
									<Options
										name="intFrom"
										label="Counted from"
										value={[interval?.from ?? "taken"]}
										options={[
											{ id: "taken", label: "When I took the last one", meaning: "Take one late and the next one moves too." },
											{ id: "clock", label: "The first dose", meaning: "The times stay the same, whenever I take it." },
										]}
									/>
									<Line name="first" label="First dose" type="datetime-local" value={interval ? toLocalInput(interval.first, tz) : ""} hint={`Empty means now. In your time zone, ${tz}.`} />
								</>
							),
						},
					]}
				/>
			</Group>

			<Group title="Stock">
				{!p && <Line name="stock" label="How many do you have now?" {...number} min="0" placeholder="30" required hint="Counted like a dose." />}
				<Options
					name="ongoing"
					label="How long you take it"
					hideLabel
					many
					value={!p || p.restockThreshold !== null ? ["1"] : []}
					options={[
						{
							id: "1",
							label: "I take this all the time",
							meaning: "Off: a pill for a while, like a cold remedy. It is archived when the stock runs out.",
							inside: <Line name="threshold" label="Tell me to buy more when this many are left" value={String(p?.restockThreshold ?? 10)} {...number} />,
						},
					]}
				/>
			</Group>

			<Group title="Reminder" about="How it reminds you, on the phone.">
				<Options
					name="reminder"
					label="Reminder"
					hideLabel
					value={[p?.reminder ?? "alarm"]}
					options={[
						{ id: "alarm", label: "Loud alarm", meaning: "Rings through silent mode until you answer." },
						{
							id: "nag",
							label: "Notification that comes back",
							meaning: "Again every few minutes until you answer.",
							inside: (
								<Beside>
									<Line name="nagEveryMin" label="Every (minutes)" value={String(p?.nagEveryMin ?? 10)} {...whole} />
									<Line name="nagMax" label="At most (times)" value={String(p?.nagMax ?? 6)} {...whole} />
								</Beside>
							),
						},
						{ id: "single", label: "One notification", meaning: "Shown once." },
					]}
				/>
				<Options
					name="nightAlarm"
					label="At night"
					hideLabel
					many
					value={p?.nightAlarm ? ["1"] : []}
					options={[{ id: "1", label: "Loud alarm at night", meaning: "From 22:00 to 07:00 a notification rings like an alarm, so it can wake you." }]}
				/>
				<Fold label="Snooze and missed doses" open={refused}>
					<Beside>
						<Line name="snoozeMin" label="Snooze (minutes)" value={String(p?.snoozeMin ?? 10)} {...whole} />
						<Line name="missedAfterMin" label="Missed after (minutes)" value={String(p?.missedAfterMin ?? 120)} {...whole} />
					</Beside>
				</Fold>
			</Group>
			<FormEnd save={p ? "Save changes" : "Add pill"} cancel={cancel} />
		</Form>
	);
}

const oneOf = <T extends string>(all: readonly T[], value: string, otherwise: T): T => (all.includes(value as T) ? (value as T) : otherwise);

/** The pill a submitted form describes, or a 400 saying what is wrong. */
export function pillFromForm(f: FormData, tz: string, existing: Pill | null, at: number): PillInput {
	const text = (k: string) => textOf(f, k).trim();
	const number = (k: string, what: string) => {
		const v = Number(text(k) || Number.NaN);
		if (!Number.isFinite(v)) throw new HttpError(400, `${what} must be a number`);
		return v;
	};
	let schedule: Schedule | string;
	if (text("schedule") === "interval") {
		const old = existing?.schedule.type === "interval" ? existing.schedule : null;
		const everyMinutes = number("intEvery", "Time between doses") * (text("intUnit") === "minutes" ? 1 : 60);
		if (!Number.isInteger(everyMinutes) || everyMinutes < 5 || everyMinutes > MAX_EVERY_MINUTES) throw new HttpError(400, "Time between doses must be from 5 minutes to 7 days");
		const typed = text("first");
		let first = at;
		// The input holds whole minutes: an untouched one keeps the exact instant, so the schedule doesn't start afresh.
		if (old && (!typed || typed === toLocalInput(old.first, tz))) first = old.first;
		else if (typed) {
			const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(typed);
			if (!m) throw new HttpError(400, "First dose must be a date and time");
			first = zonedToEpoch(+m[1], +m[2], +m[3], +m[4], +m[5], tz);
		}
		schedule = parseSchedule({ type: "interval", everyMinutes, from: text("intFrom") === "clock" ? "clock" : "taken", first });
	} else {
		const old = existing?.schedule.type === "calendar" ? existing.schedule : null;
		const every = number("every", "Repeat every");
		if (!Number.isInteger(every) || every < 1 || every > 365) throw new HttpError(400, "Repeat every must be a whole number from 1 to 365");
		const unit = oneOf(["day", "week", "month"], text("unit"), "day");
		const times = Array.from({ length: MAX_TIMES }, (_, i) => text(`time${i}`)).filter(Boolean);
		if (!times.length) throw new HttpError(400, "Enter at least one time");
		const start = old && old.every === every && old.unit === unit ? old.start : localDateTime(at, tz).date;
		schedule = parseSchedule({ type: "calendar", every, unit, times, start });
	}
	if (typeof schedule === "string") throw new HttpError(400, schedule);
	const ongoing = textsOf(f, "ongoing").includes("1");
	const stock = existing ? undefined : number("stock", "Stock");
	if (stock !== undefined && stock < 0) throw new HttpError(400, "Stock can't be negative");
	if (!ongoing && !existing && !(stock! > 0)) throw new HttpError(400, "A temporary pill needs some stock: it ends when it runs out");
	const form = oneOf(FORMS, text("form"), "tablet");
	const doseUnit = form === "other" ? text("doseUnit") : existing?.form === form ? existing.doseUnit : UNITS[form];
	if (!doseUnit) throw new HttpError(400, "Say what one dose is called (puff, patch, scoop…)");
	const reminder = oneOf(REMINDERS, text("reminder"), "alarm");
	return validatePill({
		name: text("name"),
		strength: text("strength"),
		form,
		doseAmount: number("doseAmount", "One dose"),
		doseUnit,
		color: text("color"),
		icon: text("icon"),
		notes: text("notes"),
		schedule,
		reminder,
		nightAlarm: reminder !== "alarm" && textsOf(f, "nightAlarm").includes("1"),
		snoozeMin: number("snoozeMin", "Snooze"),
		nagEveryMin: number("nagEveryMin", "Repeat every"),
		nagMax: number("nagMax", "Repeat at most"),
		missedAfterMin: number("missedAfterMin", "Missed after"),
		restockThreshold: ongoing ? number("threshold", "The restock level") : null,
		stock,
	});
}

/** The model's own checks on a pill (ranges, lengths), so a bad form value is a 400 here as it is for a phone. */
function validatePill(input: PillInput): PillInput {
	const { stock, ...rest } = input;
	const p = parsePill({ id: "formcheck00", ...rest, startAt: 0, archivedAt: null, updatedAt: 0 });
	if ("deleted" in p) throw new HttpError(400, "Bad pill");
	const { id: _id, startAt: _s, archivedAt: _a, updatedAt: _u, ...fields } = p;
	return { ...fields, stock };
}
