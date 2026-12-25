// Pills, doses and stock entries as the API carries them: types, and validation of what a client sends.
import { HttpError } from "@coco/worker-kit";
import { parseSchedule, type DoseStatus, type Schedule } from "./schedule";

export const FORMS = ["tablet", "capsule", "liquid", "drops", "sachet", "injection", "other"] as const;
export type Form = (typeof FORMS)[number];
export const REMINDERS = ["alarm", "nag", "single"] as const;
export type Reminder = (typeof REMINDERS)[number];
export const STOCK_KINDS = ["start", "refill", "adjust"] as const;
export type StockKind = (typeof STOCK_KINDS)[number];

export interface Pill {
	id: string;
	name: string;
	strength: string;
	form: Form;
	doseAmount: number;
	doseUnit: string;
	color: string;
	/** An emoji shown on the colour. */
	icon: string;
	notes: string;
	schedule: Schedule;
	startAt: number;
	reminder: Reminder;
	/** At night (22:00–07:00 on the phone) a `nag` or `single` reminder rings as an `alarm`. */
	nightAlarm: boolean;
	snoozeMin: number;
	nagEveryMin: number;
	nagMax: number;
	missedAfterMin: number;
	/** Null: a temporary pill, archived when its stock runs out. */
	restockThreshold: number | null;
	archivedAt: number | null;
	updatedAt: number;
}

export interface Dose {
	pillId: string;
	dueAt: number;
	status: DoseStatus;
	at: number;
	amount: number;
	updatedAt: number;
}

export interface StockEntry {
	id: string;
	pillId: string;
	kind: StockKind;
	delta: number;
	at: number;
	note: string;
	updatedAt: number;
	deleted: boolean;
}

/** A pill that was deleted: only its id and when. */
export interface PillTombstone {
	id: string;
	deleted: true;
	updatedAt: number;
}

export const MAX_CHANGES = 500;

const bad = (message: string): never => {
	throw new HttpError(400, message);
};
const isObject = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);
const ID = /^[A-Za-z0-9_-]{8,64}$/;
const COLOR = /^#[0-9a-fA-F]{6}$/;
const intIn = (v: unknown, lo: number, hi: number, what: string): number => (Number.isInteger(v) && (v as number) >= lo && (v as number) <= hi ? (v as number) : bad(`${what} must be a whole number from ${lo} to ${hi}`));
const time = (v: unknown, what: string): number => (Number.isInteger(v) && (v as number) >= 0 && (v as number) < 4_102_444_800_000 ? (v as number) : bad(`${what} must be a time in epoch milliseconds`));
const amount = (v: unknown, what: string): number => (typeof v === "number" && Number.isFinite(v) && v > 0 && v <= 100_000 ? v : bad(`${what} must be a positive number`));
/** Trimmed, with `\n` line breaks (a browser's form sends `\r\n`). */
const text = (v: unknown, max: number, what: string, required = false): string => {
	const s = v === undefined || v === null ? "" : typeof v === "string" ? v.replace(/\r\n?/g, "\n").trim() : bad(`${what} must be text`);
	if (s.length > max || (required && !s)) bad(`${what} must be ${required ? "1" : "0"}–${max} characters`);
	return s;
};

export const validId = (v: unknown, what = "id"): string => (typeof v === "string" && ID.test(v) ? v : bad(`${what} must be 8–64 characters of A-Z, a-z, 0-9, _ and -`));

/** A pill (or its tombstone) as a client sends it. */
export function parsePill(raw: unknown): Pill | PillTombstone {
	if (!isObject(raw)) return bad("Every pill must be an object");
	const id = validId(raw.id, "pill id");
	const updatedAt = time(raw.updatedAt, "updatedAt");
	if (raw.deleted === true) return { id, deleted: true, updatedAt };
	const schedule = parseSchedule(raw.schedule);
	if (typeof schedule === "string") return bad(schedule);
	const form = raw.form === undefined ? "tablet" : (FORMS as readonly unknown[]).includes(raw.form) ? (raw.form as Form) : bad(`form must be one of ${FORMS.join(", ")}`);
	const reminder = raw.reminder === undefined ? "alarm" : (REMINDERS as readonly unknown[]).includes(raw.reminder) ? (raw.reminder as Reminder) : bad(`reminder must be one of ${REMINDERS.join(", ")}`);
	const color = raw.color === undefined ? "#3a7bd5" : typeof raw.color === "string" && COLOR.test(raw.color) ? raw.color.toLowerCase() : bad("color must be like #3a7bd5");
	const restock = raw.restockThreshold ?? null;
	if (restock !== null && !(typeof restock === "number" && Number.isFinite(restock) && restock >= 0 && restock <= 100_000)) bad("restockThreshold must be a number of 0 or more, or null");
	const archivedAt = raw.archivedAt ?? null;
	return {
		id,
		name: text(raw.name, 100, "name", true),
		strength: text(raw.strength, 60, "strength"),
		form,
		doseAmount: amount(raw.doseAmount ?? 1, "doseAmount"),
		doseUnit: text(raw.doseUnit ?? "tablet", 20, "doseUnit", true),
		color,
		icon: text(raw.icon ?? "💊", 16, "icon", true),
		notes: text(raw.notes, 500, "notes"),
		schedule,
		startAt: time(raw.startAt ?? 0, "startAt"),
		reminder,
		nightAlarm: raw.nightAlarm === undefined ? false : typeof raw.nightAlarm === "boolean" ? raw.nightAlarm : bad("nightAlarm must be true or false"),
		snoozeMin: intIn(raw.snoozeMin ?? 10, 1, 240, "snoozeMin"),
		nagEveryMin: intIn(raw.nagEveryMin ?? 10, 1, 240, "nagEveryMin"),
		nagMax: intIn(raw.nagMax ?? 6, 0, 50, "nagMax"),
		missedAfterMin: intIn(raw.missedAfterMin ?? 120, 1, 1440, "missedAfterMin"),
		restockThreshold: restock as number | null,
		archivedAt: archivedAt === null ? null : time(archivedAt, "archivedAt"),
		updatedAt,
	};
}

export function parseDose(raw: unknown): Dose {
	if (!isObject(raw)) return bad("Every dose must be an object");
	if (raw.status !== "taken" && raw.status !== "skipped" && raw.status !== "missed") bad("status must be taken, skipped or missed");
	return {
		pillId: validId(raw.pillId, "pillId"),
		dueAt: time(raw.dueAt, "dueAt"),
		status: raw.status as DoseStatus,
		at: time(raw.at, "at"),
		amount: typeof raw.amount === "number" && Number.isFinite(raw.amount) && raw.amount >= 0 && raw.amount <= 100_000 ? raw.amount : bad("amount must be a number of 0 or more"),
		updatedAt: time(raw.updatedAt, "updatedAt"),
	};
}

export function parseStockEntry(raw: unknown): StockEntry {
	if (!isObject(raw)) return bad("Every stock entry must be an object");
	if (!(STOCK_KINDS as readonly unknown[]).includes(raw.kind)) bad(`kind must be one of ${STOCK_KINDS.join(", ")}`);
	if (typeof raw.delta !== "number" || !Number.isFinite(raw.delta) || Math.abs(raw.delta) > 1_000_000) bad("delta must be a number");
	return {
		id: validId(raw.id, "stock entry id"),
		pillId: validId(raw.pillId, "pillId"),
		kind: raw.kind as StockKind,
		delta: raw.delta as number,
		at: time(raw.at, "at"),
		note: text(raw.note, 200, "note"),
		updatedAt: time(raw.updatedAt, "updatedAt"),
		deleted: raw.deleted === true,
	};
}

/** The body of POST /sync, validated. */
export interface SyncRequest {
	cursor: number;
	pills: (Pill | PillTombstone)[];
	doses: Dose[];
	stock: StockEntry[];
}

export function parseSyncRequest(raw: unknown): SyncRequest {
	if (!isObject(raw)) return bad("Expected a JSON object");
	const list = (v: unknown, what: string): unknown[] => (v === undefined ? [] : Array.isArray(v) ? v : bad(`${what} must be a list`));
	const pills = list(raw.pills, "pills");
	const doses = list(raw.doses, "doses");
	const stock = list(raw.stock, "stock");
	if (pills.length + doses.length + stock.length > MAX_CHANGES) bad(`At most ${MAX_CHANGES} changes at a time`);
	if (raw.cursor !== undefined && !(Number.isInteger(raw.cursor) && (raw.cursor as number) >= 0)) bad("cursor must be a whole number");
	return { cursor: (raw.cursor as number | undefined) ?? 0, pills: pills.map(parsePill), doses: doses.map(parseDose), stock: stock.map(parseStockEntry) };
}
