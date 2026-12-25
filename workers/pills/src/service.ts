// What the web app and the read API do with pills: derived state, answering doses, saving pills, stock. Every change
// goes through applyChanges, like a phone's sync, so the revision order and the other phones' nudge are the same.
import type { PillDose, PillDoses } from "@coco/calendar-sdk";
import { HttpError } from "@coco/worker-kit";
import type { Dose, Pill, StockEntry } from "./model";
import { now as clock, type AppEnv } from "./lib";
import { pushToUser, syncPush } from "./push";
import { missedWithoutRecord, nextDose, occurrences, type DoseRecord, type Occurrence, type Schedule } from "./schedule";
import { getSettings } from "./settings";
import { applyChanges, getPill, listPills, recordsOf, stockByPill, type Changes } from "./store";
import { doseText } from "./web/text";

const MINUTE = 60_000;
const DAY = 86_400_000;
/** Calendar pills only need the recent past to work out what is due; interval chains need everything since the schedule began. */
const RECENT = 35 * DAY;

export const newId = () => crypto.randomUUID();

/** Writes changes and nudges the user's phones to sync. `exceptSession`: the phone that made them. */
export async function commit(env: AppEnv, userId: number, changes: Changes, exceptSession?: string): Promise<void> {
	if (!(await applyChanges(env, userId, changes))) return;
	await Promise.all([
		pushToUser(env, userId, syncPush, { except: exceptSession }).catch((err) => console.error("sync push failed", String(err))),
		tellCalendar(env, userId),
	]);
}

/** Coco Calendar shows the doses: it reads them again. It also does so by itself now and then, so a failure is only a delay. */
export const tellCalendar = (env: AppEnv, userId: number): Promise<void> => (async () => env.CALENDAR?.pillsChanged(userId))().catch((err) => console.error("calendar not told", String(err)));

const recordsSince = (p: Pill, at: number) => (p.schedule.type === "interval" && p.schedule.from === "taken" ? p.startAt : Math.max(p.startAt, at - RECENT));

export interface PillState {
	pill: Pill;
	stock: number;
	active: boolean;
	/** At or below the restock threshold (ongoing pills only). */
	low: boolean;
	next: Occurrence | null;
}

/** Writes the `missed` record of every dose whose window has passed unanswered. Done before anything reads doses. */
export async function reconcileMissed(env: AppEnv, userId: number, timeZone: string, at = clock()): Promise<number> {
	const doses: Dose[] = [];
	for (const p of (await listPills(env, userId)).filter((x) => !x.archivedAt)) {
		const recs = await recordsOf(env, userId, p.id, recordsSince(p, at));
		for (const dueAt of missedWithoutRecord(occurrences(p, recs, timeZone, at, Math.max(p.startAt, at - RECENT), at))) {
			doses.push({ pillId: p.id, dueAt, status: "missed", at: dueAt + p.missedAfterMin * MINUTE, amount: 0, updatedAt: at });
		}
	}
	await commit(env, userId, { doses });
	return doses.length;
}

export async function pillStates(env: AppEnv, userId: number, timeZone: string, at = clock()): Promise<PillState[]> {
	const [pills, stocks] = await Promise.all([listPills(env, userId), stockByPill(env, userId)]);
	const out: PillState[] = [];
	for (const pill of pills) {
		const stock = Math.max(0, stocks.get(pill.id) ?? 0);
		const active = !pill.archivedAt;
		const next = active ? nextDose(pill, await recordsOf(env, userId, pill.id, recordsSince(pill, at)), timeZone, at) : null;
		out.push({ pill, stock, active, low: active && pill.restockThreshold !== null && stock <= pill.restockThreshold, next });
	}
	return out;
}

/** The doses to show today: answerable now, later today, and what was answered today. Oldest first. */
export async function today(env: AppEnv, userId: number, timeZone: string, endOfDay: number, at = clock()): Promise<(Occurrence & { pill: Pill })[]> {
	const out: (Occurrence & { pill: Pill })[] = [];
	for (const pill of (await listPills(env, userId)).filter((p) => !p.archivedAt)) {
		const recs = await recordsOf(env, userId, pill.id, recordsSince(pill, at));
		for (const o of occurrences(pill, recs, timeZone, at, Math.max(pill.startAt, endOfDay - DAY), endOfDay)) out.push({ ...o, pill });
	}
	return out.sort((a, b) => a.dueAt - b.dueAt || a.pill.name.localeCompare(b.pill.name));
}

/** The doses due in [from, to] for Coco Calendar, oldest first per pill. Those to come are the ones there are when nobody answers any more. */
export async function dosesBetween(env: AppEnv, userId: number, from: number, to: number, at = clock()): Promise<PillDoses> {
	const { timeZone } = await getSettings(env, userId);
	const doses: PillDose[] = [];
	for (const pill of await listPills(env, userId)) {
		const recs = await recordsOf(env, userId, pill.id, Math.min(from, recordsSince(pill, at)));
		// With no end to the present, a schedule that counts from the last dose goes on after the one waiting now.
		for (const o of occurrences(pill, recs, timeZone, Infinity, Math.max(pill.startAt, from), to)) {
			const rec = recs.get(o.dueAt);
			const answered = rec && rec.status !== "missed";
			doses.push({
				pillId: pill.id,
				title: [pill.name, pill.strength].filter(Boolean).join(" "),
				notes: [`Take ${doseText(pill)}`, pill.notes].filter(Boolean).join(" · "),
				color: pill.color,
				dueAt: o.dueAt,
				status: rec?.status ?? (o.windowEnd <= at ? "missed" : "pending"),
				answeredAt: answered ? rec.at : null,
			});
		}
	}
	return { timeZone, doses };
}

/**
 * Taken or skipped for the dose due at `dueAt`. A temporary pill whose stock runs out with this dose is archived.
 * Throws 404/409 when there is no such pill or no such dose.
 */
export async function answerDose(env: AppEnv, userId: number, timeZone: string, pillId: string, dueAt: number, status: "taken" | "skipped", at = clock(), exceptSession?: string): Promise<void> {
	const pill = await getPill(env, userId, pillId);
	if (!pill) throw new HttpError(404, "No such pill");
	if (pill.archivedAt) throw new HttpError(409, "That pill is archived");
	const recs = await recordsOf(env, userId, pillId, recordsSince(pill, at));
	if (!occurrences(pill, recs, timeZone, at, dueAt, dueAt).some((o) => o.dueAt === dueAt)) throw new HttpError(409, "That dose is not on the schedule");
	const dose: Dose = { pillId, dueAt, status, at, amount: status === "taken" ? pill.doseAmount : 0, updatedAt: at };
	const changes: Changes = { doses: [dose] };
	if (status === "taken" && pill.restockThreshold === null) {
		const left = (await stockByPill(env, userId)).get(pillId) ?? 0;
		const already = recs.get(dueAt)?.status === "taken" ? pill.doseAmount : 0;
		if (left + already - pill.doseAmount <= 0) changes.pills = [{ ...pill, archivedAt: at, updatedAt: at }];
	}
	await commit(env, userId, changes, exceptSession);
}

/** What the pill form describes, before it is a pill. */
export interface PillInput extends Omit<Pill, "id" | "startAt" | "archivedAt" | "updatedAt"> {
	/** Stock to start with (a new pill only). */
	stock?: number;
}

const sameCycle = (a: Schedule, b: Schedule) => JSON.stringify(a) === JSON.stringify(b);

/** Creates a pill with its first stock entry, or changes one: a new schedule restarts the schedule from now. */
export async function savePill(env: AppEnv, userId: number, timeZone: string, id: string | null, input: PillInput, at = clock()): Promise<Pill> {
	const { stock, ...fields } = input;
	if (id === null) {
		const pill: Pill = { ...fields, id: newId(), startAt: at, archivedAt: null, updatedAt: at };
		const entry: StockEntry = { id: newId(), pillId: pill.id, kind: "start", delta: stock ?? 0, at, note: "", updatedAt: at, deleted: false };
		await commit(env, userId, { pills: [pill], stock: stock ? [entry] : [] });
		return pill;
	}
	const old = await getPill(env, userId, id);
	if (!old) throw new HttpError(404, "No such pill");
	let startAt = old.startAt;
	if (!sameCycle(old.schedule, fields.schedule)) {
		// Doses that went unanswered under the old schedule are missed for good before it changes.
		await reconcileMissed(env, userId, timeZone, at);
		startAt = at;
	}
	const pill: Pill = { ...fields, id, startAt, archivedAt: old.archivedAt, updatedAt: at };
	await commit(env, userId, { pills: [pill] });
	return pill;
}

export async function setArchived(env: AppEnv, userId: number, id: string, archived: boolean, at = clock()): Promise<void> {
	const p = await getPill(env, userId, id);
	if (!p) throw new HttpError(404, "No such pill");
	// Coming back from the archive starts the schedule afresh: nothing is owed for the time it was away.
	await commit(env, userId, { pills: [{ ...p, archivedAt: archived ? at : null, startAt: archived ? p.startAt : at, updatedAt: at }] });
}

export async function deletePill(env: AppEnv, userId: number, id: string, at = clock()): Promise<void> {
	if (!(await getPill(env, userId, id))) throw new HttpError(404, "No such pill");
	await commit(env, userId, { pills: [{ id, deleted: true, updatedAt: at }] });
}

/** "I bought 30" (refill) or "I counted 12" (adjust: `count` is what is there now). */
export async function addStock(env: AppEnv, userId: number, id: string, entry: { kind: "refill" | "adjust"; amount: number }, at = clock()): Promise<void> {
	const p = await getPill(env, userId, id);
	if (!p) throw new HttpError(404, "No such pill");
	let delta = entry.amount;
	if (entry.kind === "adjust") delta = entry.amount - ((await stockByPill(env, userId)).get(id) ?? 0);
	else if (!(entry.amount > 0)) throw new HttpError(400, "A refill must be more than 0");
	if (entry.kind === "adjust" && entry.amount < 0) throw new HttpError(400, "A count can't be negative");
	const e: StockEntry = { id: newId(), pillId: id, kind: entry.kind, delta, at, note: "", updatedAt: at, deleted: false };
	// A restocked temporary pill that had run out is not archived any more than before: the person decides (unarchive).
	await commit(env, userId, { stock: [e] });
}

/** Plain words for a schedule. */
export function scheduleText(s: Schedule): string {
	if (s.type === "interval") {
		const h = s.everyMinutes / 60;
		const every = s.everyMinutes % 60 === 0 ? `${h} hour${h === 1 ? "" : "s"}` : `${s.everyMinutes} minutes`;
		return `Every ${every}${s.from === "taken" ? ", counted from the last dose taken" : ""}`;
	}
	const unit = s.every === 1 ? s.unit : `${s.every} ${s.unit}s`;
	return `Every ${unit} at ${s.times.join(", ")}`;
}

export type { DoseRecord };
