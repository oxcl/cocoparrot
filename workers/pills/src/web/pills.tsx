// The pills: all of them, one of them, and the form that makes or changes one.
import { normalize } from "@coco/items";
import {
	Act, Actions, Button, Callout, Card, CardHead, Columns, Empty, Facts, Fold, Form, Line, Pill as Label, Row, Rows, Section, textOf, type Fact,
} from "@coco/web-ui/pages";
import { HttpError, now } from "../lib";
import { validId, type Pill } from "../model";
import { nextDose } from "../schedule";
import { addStock, deletePill, pillStates, reconcileMissed, savePill, scheduleText, setArchived, type PillState } from "../service";
import { getSettings } from "../settings";
import { getPill, listDoses, listStock, recordsOf, stockByPill } from "../store";
import { AnswerButtons, DoseRow, PillDisc, PillName } from "./pill";
import { PillForm, pillFromForm } from "./pill-form";
import { amountText, capital, dayText, doseText, nearDay, num, timeText, whenText } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";

const REMINDER_TEXT = { alarm: "Loud alarm until you answer", nag: "Notification that comes back", single: "One notification" } as const;

async function mustGet(c: Ctx): Promise<Pill> {
	const pill = await getPill(c.env, uid(c), validId(c.req.param("id")));
	if (!pill) throw new HttpError(404, "There is no such pill.");
	return pill;
}

async function listPage(c: Ctx): Promise<Response> {
	const { timeZone: tz } = await getSettings(c.env, uid(c));
	const states = await pillStates(c.env, uid(c), tz);
	const q = (c.req.query("q") ?? "").trim();
	const found = states.filter((s) => normalize(`${s.pill.name} ${s.pill.strength}`).includes(normalize(q)));
	const active = found.filter((s) => s.active);
	const archived = found.filter((s) => !s.active);
	const row = (s: PillState) => (
		<Row
			href={`/pills/${s.pill.id}`}
			lead={<PillDisc pill={s.pill} />}
			title={<PillName pill={s.pill} />}
			end={<Label tone={s.low ? "yellow" : "neutral"}>{s.stock > 0 ? `${amountText(s.stock, s.pill.doseUnit)} left` : "None left"}</Label>}
		>
			<div>{scheduleText(s.pill.schedule)}</div>
			{s.next && <div>{s.next.state === "due" ? "Due now" : `Next ${whenText(s.next.dueAt, tz)}`}</div>}
		</Row>
	);
	const add = (
		<Button href="/pills/new" kind="primary" icon="plus">
			Add a pill
		</Button>
	);
	return show(
		c,
		{ title: "Pills", path: "/pills", section: "pills", main: true, search: { value: q } },
		<>
			{q && !found.length && <Empty action={<Button href="/pills">Show all pills</Button>}>No pill matches “{q}”.</Empty>}
			{!q && !active.length && <Empty action={add}>{archived.length ? "You take no pills at the moment." : "No pills yet."}</Empty>}
			{active.length > 0 && <Rows>{active.map(row)}</Rows>}
			{archived.length > 0 && (
				<Section title="Archived" count={archived.length}>
					<Rows>{archived.map(row)}</Rows>
				</Section>
			)}
		</>,
	);
}

// ---------- New and edit ----------

async function formPage(c: Ctx, pill: Pill | null): Promise<Response> {
	const { timeZone } = await getSettings(c.env, uid(c));
	const href = pill ? `/pills/${pill.id}` : "/pills";
	return show(
		c,
		{ title: pill ? `Edit ${pill.name}` : "New pill", path: pill ? `${href}/edit` : "/pills/new", section: "pills", head: { back: { href, label: pill ? pill.name : "Pills" } } },
		<PillForm action={pill ? `${href}/edit` : "/pills/new"} cancel={href} pill={pill} tz={timeZone} />,
	);
}

async function save(c: Ctx, form: FormData, existing: Pill | null) {
	const { timeZone } = await getSettings(c.env, uid(c));
	const { id } = await savePill(c.env, uid(c), timeZone, existing?.id ?? null, pillFromForm(form, timeZone, existing, now()));
	return { to: `/pills/${id}`, says: existing ? "Changes saved" : "Pill added" };
}

// ---------- One pill ----------

async function pillPage(c: Ctx): Promise<Response> {
	const { timeZone: tz } = await getSettings(c.env, uid(c));
	await reconcileMissed(c.env, uid(c), tz);
	const pill = await mustGet(c);
	const { id } = pill;
	const here = `/pills/${id}`;
	const [stock, entries, doses, records] = await Promise.all([
		stockByPill(c.env, uid(c)),
		listStock(c.env, uid(c), id),
		listDoses(c.env, uid(c), { pillId: id, limit: 30 }),
		recordsOf(c.env, uid(c), id, pill.startAt),
	]);
	const left = Math.max(0, stock.get(id) ?? 0);
	const next = pill.archivedAt ? null : nextDose(pill, records, tz, now());
	const low = !pill.archivedAt && pill.restockThreshold !== null && left <= pill.restockThreshold;
	const due = next?.state === "due";
	const facts: Fact[] = [
		{ label: "Schedule", icon: "calendar", value: scheduleText(pill.schedule) },
		{ label: "Kind", icon: "pill", value: capital(pill.form) },
		{ label: "Reminder", icon: "bell", value: `${REMINDER_TEXT[pill.reminder]}${pill.nightAlarm && pill.reminder !== "alarm" ? ". At night, a loud alarm" : ""}` },
		{ label: "Stock", icon: "archive", value: pill.restockThreshold === null ? "Archived when it runs out" : `Reminds you at ${amountText(pill.restockThreshold, pill.doseUnit)}` },
		...(pill.notes ? [{ label: "Notes", icon: "note", value: pill.notes } as const] : []),
	];
	return show(
		c,
		{
			title: pill.name,
			path: here,
			section: "pills",
			head: {
				back: { href: "/pills", label: "Pills" },
				lead: <PillDisc pill={pill} size="l" />,
				about: pill.strength,
				actions: (
					<Button href={`${here}/edit`} icon="edit">
						Edit
					</Button>
				),
			},
		},
		<>
			{pill.archivedAt && (
				<Callout tone="yellow" icon="archive">
					Archived {nearDay(pill.archivedAt, tz) ?? `on ${dayText(pill.archivedAt, tz)}`}. It has no reminders.
				</Callout>
			)}
			<Columns
				aside={
					<>
						<Section title="Stock" id="stock">
							<Card class="pad">
								<CardHead lead={null} title={left > 0 ? `${amountText(left, pill.doseUnit)} left` : "None left"}>
									{low && <Label tone="yellow">Running low</Label>}
								</CardHead>
								<Form action={`${here}/refill`}>
									<Line name="bought" label="I bought" type="number" step="any" min="0.01" inputmode="decimal" placeholder="30" required />
									<Button icon="plus">Add</Button>
								</Form>
								<Fold label="Correct the count">
									<Form action={`${here}/count`}>
										<Line name="counted" label="I counted" type="number" step="any" min="0" inputmode="decimal" placeholder={num(left)} required />
										<Button icon="check">Save the count</Button>
									</Form>
								</Fold>
							</Card>
						</Section>
						{entries.length > 0 && (
							<Section title="Stock changes">
								<Rows>
									{entries.map((e) => (
										<Row title={e.kind === "start" ? "Started with" : e.kind === "refill" ? "Added" : "Counted"} end={<b>{e.delta > 0 ? `+${num(e.delta)}` : num(e.delta).replace("-", "−")}</b>}>
											<div>{capital(whenText(e.at, tz))}</div>
										</Row>
									))}
								</Rows>
							</Section>
						)}
					</>
				}
			>
				<Card class="pad">
					<CardHead lead={null} title={doseText(pill)}>
						<div class="muted">
							{due ? `Due at ${timeText(next.dueAt, tz)}, missed after ${timeText(next.windowEnd, tz)}` : next ? `Next dose ${whenText(next.dueAt, tz)}` : "No next dose"}
						</div>
					</CardHead>
					{due && <AnswerButtons pillId={id} dueAt={next.dueAt} />}
				</Card>
				<Card class="pad">
					<Facts facts={facts} />
				</Card>
				<Section title="Recent doses">
					{doses.length ? (
						<Rows>
							{doses.map((d) => (
								<DoseRow dose={d} tz={tz} pill={pill} day={capital(nearDay(d.dueAt, tz) ?? dayText(d.dueAt, tz))} />
							))}
						</Rows>
					) : (
						<Empty>No doses yet.</Empty>
					)}
				</Section>
				<Section title={pill.archivedAt ? "Bring back or delete" : "Archive or delete"}>
					<Actions>
						<Act action={`${here}/archive`} label={pill.archivedAt ? "Bring back" : "Archive"} icon={pill.archivedAt ? "unarchive" : "archive"} fields={{ archived: pill.archivedAt ? "" : "1" }} />
					</Actions>
					<Fold label={`Delete ${pill.name}`} icon="trash">
						<p>Its stock and its whole history go with it. This can't be undone.</p>
						<Act action={`${here}/delete`} label="Delete for good" kind="danger" icon="trash" />
					</Fold>
				</Section>
			</Columns>
		</>,
	);
}

export function pillPages(web: Web): void {
	web.get("/pills", listPage);
	web.get("/pills/new", (c) => formPage(c, null));
	onPost(web, "/pills/new", (c, form) => save(c, form, null), (c) => formPage(c, null));
	web.get("/pills/:id", pillPage);
	web.get("/pills/:id/edit", async (c) => formPage(c, await mustGet(c)));
	onPost(web, "/pills/:id/edit", async (c, form) => save(c, form, await mustGet(c)), async (c) => formPage(c, await mustGet(c)));

	const stock = (path: string, field: string, kind: "refill" | "adjust") =>
		onPost(
			web,
			`/pills/:id/${path}`,
			async (c, form) => {
				const id = validId(c.req.param("id"));
				const amount = Number(textOf(form, field).trim() || Number.NaN);
				if (!Number.isFinite(amount)) throw new HttpError(400, "Enter a number");
				await addStock(c.env, uid(c), id, { kind, amount });
				return { to: `/pills/${id}`, says: "Stock updated" };
			},
			pillPage,
		);
	stock("refill", "bought", "refill");
	stock("count", "counted", "adjust");

	onPost(web, "/pills/:id/archive", async (c, form) => {
		const { id } = await mustGet(c);
		const archived = textOf(form, "archived") === "1";
		await setArchived(c.env, uid(c), id, archived);
		return { to: `/pills/${id}`, says: archived ? "Pill archived" : "The pill is back, starting now" };
	});

	onPost(web, "/pills/:id/delete", async (c) => {
		await deletePill(c.env, uid(c), validId(c.req.param("id")));
		return { to: "/pills", says: "Pill deleted" };
	});
}
