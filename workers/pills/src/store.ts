// The database: what a sync writes (with the merge rules of docs/pills/API.md "Sync") and what it reads back.
import type { AppEnv } from "./lib";
import type { Dose, Pill, PillTombstone, StockEntry } from "./model";
import type { DoseRecord } from "./schedule";

/** Rows an answer to /sync holds at most (plus the ones that share the revision of the last). */
export const PULL_LIMIT = 2000;

type PillRow = {
	id: string;
	name: string;
	strength: string;
	form: Pill["form"];
	dose_amount: number;
	dose_unit: string;
	color: string;
	icon: string;
	notes: string;
	schedule: string;
	start_at: number;
	reminder: Pill["reminder"];
	night_alarm: number;
	snooze_min: number;
	nag_every_min: number;
	nag_max: number;
	missed_after_min: number;
	restock_threshold: number | null;
	archived_at: number | null;
	updated_at: number;
	deleted: number;
};
const PILL_COLUMNS =
	"id, name, strength, form, dose_amount, dose_unit, color, icon, notes, schedule, start_at, reminder, night_alarm, snooze_min, nag_every_min, nag_max, missed_after_min, restock_threshold, archived_at, updated_at, deleted";

const toPill = (r: PillRow): Pill => ({
	id: r.id,
	name: r.name,
	strength: r.strength,
	form: r.form,
	doseAmount: r.dose_amount,
	doseUnit: r.dose_unit,
	color: r.color,
	icon: r.icon,
	notes: r.notes,
	schedule: JSON.parse(r.schedule),
	startAt: r.start_at,
	reminder: r.reminder,
	nightAlarm: !!r.night_alarm,
	snoozeMin: r.snooze_min,
	nagEveryMin: r.nag_every_min,
	nagMax: r.nag_max,
	missedAfterMin: r.missed_after_min,
	restockThreshold: r.restock_threshold,
	archivedAt: r.archived_at,
	updatedAt: r.updated_at,
});

type DoseRow = { pill_id: string; due_at: number; status: Dose["status"]; at: number; amount: number; updated_at: number };
const toDose = (r: DoseRow): Dose => ({ pillId: r.pill_id, dueAt: r.due_at, status: r.status, at: r.at, amount: r.amount, updatedAt: r.updated_at });

type StockRow = { id: string; pill_id: string; kind: StockEntry["kind"]; delta: number; at: number; note: string; updated_at: number; deleted: number };
const toStock = (r: StockRow): StockEntry => ({ id: r.id, pillId: r.pill_id, kind: r.kind, delta: r.delta, at: r.at, note: r.note, updatedAt: r.updated_at, deleted: !!r.deleted });

const isTombstone = (p: Pill | PillTombstone): p is PillTombstone => "deleted" in p;

/** Makes sure the user has a settings row (it also holds the revision counter). */
export async function ensureUser(env: AppEnv, userId: number): Promise<void> {
	await env.DB.prepare("INSERT INTO pills_settings (user_id) VALUES (?) ON CONFLICT DO NOTHING").bind(userId).run();
}

export interface Changes {
	pills?: (Pill | PillTombstone)[];
	doses?: Dose[];
	stock?: StockEntry[];
}

/**
 * Writes what a device changed. One revision is taken for the whole call and stamps every row it wrote, inside the
 * batch (one transaction), so the order of revisions is the order of commits.
 * - Pill: the newest `updatedAt` wins, a tie goes to the newcomer. A deleted pill takes its doses and stock with it.
 * - Dose: taken and skipped beat missed; between two answers the newest `updatedAt` wins.
 * - Stock entry: only `deleted` and `note` ever change; the newest `updatedAt` wins.
 */
export async function applyChanges(env: AppEnv, userId: number, changes: Changes): Promise<boolean> {
	const pills = changes.pills ?? [];
	const doses = changes.doses ?? [];
	const stock = changes.stock ?? [];
	if (!pills.length && !doses.length && !stock.length) return false;
	await ensureUser(env, userId);
	const rev = "(SELECT rev FROM pills_settings WHERE user_id = ?1)";
	const db = env.DB;
	const statements: D1PreparedStatement[] = [db.prepare("UPDATE pills_settings SET rev = rev + 1 WHERE user_id = ?").bind(userId)];

	for (const p of pills) {
		if (isTombstone(p)) {
			statements.push(
				db
					.prepare(
						`INSERT INTO pills_pills (user_id, id, updated_at, deleted, rev) VALUES (?1, ?2, ?3, 1, ${rev})
						 ON CONFLICT (user_id, id) DO UPDATE SET deleted = 1, updated_at = excluded.updated_at, rev = excluded.rev WHERE excluded.updated_at >= pills_pills.updated_at`,
					)
					.bind(userId, p.id, p.updatedAt),
			);
		} else {
			statements.push(
				db
					.prepare(
						`INSERT INTO pills_pills (user_id, id, name, strength, form, dose_amount, dose_unit, color, icon, notes, schedule, start_at, reminder, night_alarm, snooze_min, nag_every_min, nag_max, missed_after_min, restock_threshold, archived_at, updated_at, deleted, rev)
						 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, 0, ${rev})
						 ON CONFLICT (user_id, id) DO UPDATE SET name = excluded.name, strength = excluded.strength, form = excluded.form, dose_amount = excluded.dose_amount,
						   dose_unit = excluded.dose_unit, color = excluded.color, icon = excluded.icon, notes = excluded.notes, schedule = excluded.schedule, start_at = excluded.start_at,
						   reminder = excluded.reminder, night_alarm = excluded.night_alarm, snooze_min = excluded.snooze_min, nag_every_min = excluded.nag_every_min, nag_max = excluded.nag_max,
						   missed_after_min = excluded.missed_after_min, restock_threshold = excluded.restock_threshold, archived_at = excluded.archived_at,
						   updated_at = excluded.updated_at, deleted = 0, rev = excluded.rev
						 WHERE excluded.updated_at >= pills_pills.updated_at`,
					)
					.bind(
						userId,
						p.id,
						p.name,
						p.strength,
						p.form,
						p.doseAmount,
						p.doseUnit,
						p.color,
						p.icon,
						p.notes,
						JSON.stringify(p.schedule),
						p.startAt,
						p.reminder,
						p.nightAlarm ? 1 : 0,
						p.snoozeMin,
						p.nagEveryMin,
						p.nagMax,
						p.missedAfterMin,
						p.restockThreshold,
						p.archivedAt,
						p.updatedAt,
					),
			);
		}
	}

	for (const d of doses) {
		statements.push(
			db
				.prepare(
					`INSERT INTO pills_doses (user_id, pill_id, due_at, status, at, amount, updated_at, rev) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ${rev})
					 ON CONFLICT (user_id, pill_id, due_at) DO UPDATE SET status = excluded.status, at = excluded.at, amount = excluded.amount, updated_at = excluded.updated_at, rev = excluded.rev
					 WHERE pills_doses.status = 'missed' OR (excluded.status <> 'missed' AND excluded.updated_at >= pills_doses.updated_at)`,
				)
				.bind(userId, d.pillId, d.dueAt, d.status, d.at, d.amount, d.updatedAt),
		);
	}

	for (const s of stock) {
		statements.push(
			db
				.prepare(
					`INSERT INTO pills_stock_entries (user_id, id, pill_id, kind, delta, at, note, updated_at, deleted, rev) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ${rev})
					 ON CONFLICT (user_id, id) DO UPDATE SET note = excluded.note, deleted = excluded.deleted, updated_at = excluded.updated_at, rev = excluded.rev
					 WHERE excluded.updated_at >= pills_stock_entries.updated_at`,
				)
				.bind(userId, s.id, s.pillId, s.kind, s.delta, s.at, s.note, s.updatedAt, s.deleted ? 1 : 0),
		);
	}

	// What belongs to a deleted pill goes (a device that hadn't heard may still send a dose for it).
	statements.push(db.prepare("DELETE FROM pills_doses WHERE user_id = ?1 AND pill_id IN (SELECT id FROM pills_pills WHERE user_id = ?1 AND deleted = 1)").bind(userId));
	statements.push(db.prepare("DELETE FROM pills_stock_entries WHERE user_id = ?1 AND pill_id IN (SELECT id FROM pills_pills WHERE user_id = ?1 AND deleted = 1)").bind(userId));
	await db.batch(statements);
	return true;
}

export interface Pulled {
	cursor: number;
	more: boolean;
	pills: (Pill | PillTombstone)[];
	doses: Dose[];
	stock: StockEntry[];
}

/** Everything changed after revision `cursor`, at most about PULL_LIMIT rows; `cursor` of the answer says how far it got. */
export async function pullSince(env: AppEnv, userId: number, cursor: number): Promise<Pulled> {
	await ensureUser(env, userId);
	const db = env.DB;
	const current = (await db.prepare("SELECT rev FROM pills_settings WHERE user_id = ?").bind(userId).first<{ rev: number }>())!.rev;
	if (cursor >= current) return { cursor: current, more: false, pills: [], doses: [], stock: [] };
	const edge = await db
		.prepare(
			`SELECT rev FROM (
				SELECT rev FROM pills_pills WHERE user_id = ?1 AND rev > ?2 UNION ALL
				SELECT rev FROM pills_doses WHERE user_id = ?1 AND rev > ?2 UNION ALL
				SELECT rev FROM pills_stock_entries WHERE user_id = ?1 AND rev > ?2
			) ORDER BY rev LIMIT 1 OFFSET ?3`,
		)
		.bind(userId, cursor, PULL_LIMIT - 1)
		.first<{ rev: number }>();
	const upper = edge && edge.rev < current ? edge.rev : current;
	const [p, d, s] = await db.batch([
		db.prepare(`SELECT ${PILL_COLUMNS} FROM pills_pills WHERE user_id = ? AND rev > ? AND rev <= ? ORDER BY rev`).bind(userId, cursor, upper),
		db.prepare("SELECT pill_id, due_at, status, at, amount, updated_at FROM pills_doses WHERE user_id = ? AND rev > ? AND rev <= ? ORDER BY rev").bind(userId, cursor, upper),
		db.prepare("SELECT id, pill_id, kind, delta, at, note, updated_at, deleted FROM pills_stock_entries WHERE user_id = ? AND rev > ? AND rev <= ? ORDER BY rev").bind(userId, cursor, upper),
	]);
	return {
		cursor: upper,
		more: upper < current,
		pills: (p.results as PillRow[]).map((r) => (r.deleted ? { id: r.id, deleted: true as const, updatedAt: r.updated_at } : toPill(r))),
		doses: (d.results as DoseRow[]).map(toDose),
		stock: (s.results as StockRow[]).map(toStock),
	};
}

// ---------- Reading for the web and the read API ----------

/** The user's pills that exist, by name. */
export async function listPills(env: AppEnv, userId: number): Promise<Pill[]> {
	const { results } = await env.DB.prepare(`SELECT ${PILL_COLUMNS} FROM pills_pills WHERE user_id = ? AND deleted = 0 ORDER BY name COLLATE NOCASE, id`).bind(userId).all<PillRow>();
	return results.map(toPill);
}

export async function getPill(env: AppEnv, userId: number, id: string): Promise<Pill | null> {
	const r = await env.DB.prepare(`SELECT ${PILL_COLUMNS} FROM pills_pills WHERE user_id = ? AND id = ? AND deleted = 0`).bind(userId, id).first<PillRow>();
	return r ? toPill(r) : null;
}

/** Stock of every pill: starts, refills and counts, minus what was taken. Can dip below 0 (taking more than was counted). */
export async function stockByPill(env: AppEnv, userId: number): Promise<Map<string, number>> {
	const [entries, taken] = await env.DB.batch([
		env.DB.prepare("SELECT pill_id, COALESCE(SUM(delta), 0) AS n FROM pills_stock_entries WHERE user_id = ? AND deleted = 0 GROUP BY pill_id").bind(userId),
		env.DB.prepare("SELECT pill_id, COALESCE(SUM(amount), 0) AS n FROM pills_doses WHERE user_id = ? AND status = 'taken' GROUP BY pill_id").bind(userId),
	]);
	const out = new Map<string, number>();
	for (const r of entries.results as { pill_id: string; n: number }[]) out.set(r.pill_id, r.n);
	for (const r of taken.results as { pill_id: string; n: number }[]) out.set(r.pill_id, (out.get(r.pill_id) ?? 0) - r.n);
	for (const [k, v] of out) out.set(k, Math.round(v * 1e6) / 1e6);
	return out;
}

/** The recorded doses of a pill (or of all pills) from `since` on, by due time. */
export async function recordsOf(env: AppEnv, userId: number, pillId: string, since = 0): Promise<Map<number, DoseRecord>> {
	const { results } = await env.DB.prepare("SELECT due_at, status, at FROM pills_doses WHERE user_id = ? AND pill_id = ? AND due_at >= ?").bind(userId, pillId, since).all<{ due_at: number; status: DoseRecord["status"]; at: number }>();
	return new Map(results.map((r) => [r.due_at, { dueAt: r.due_at, status: r.status, at: r.at }]));
}

/** Where a page of doses ends: the due time and pill of its last one (several pills share due times). */
export interface DoseCursor {
	dueAt: number;
	pillId: string;
}

/** Doses newest first, for the history; `before`: only those that come after that one in this order. */
export async function listDoses(env: AppEnv, userId: number, opts: { pillId?: string; limit: number; before?: DoseCursor }): Promise<Dose[]> {
	const { results } = await env.DB.prepare(
		`SELECT pill_id, due_at, status, at, amount, updated_at FROM pills_doses WHERE user_id = ?1 AND (?2 IS NULL OR pill_id = ?2) AND (due_at, pill_id) < (?3, ?4) ORDER BY due_at DESC, pill_id DESC LIMIT ?5`,
	)
		.bind(userId, opts.pillId ?? null, opts.before?.dueAt ?? Number.MAX_SAFE_INTEGER, opts.before?.pillId ?? "", opts.limit)
		.all<DoseRow>();
	return results.map(toDose);
}

export async function listStock(env: AppEnv, userId: number, pillId: string): Promise<StockEntry[]> {
	const { results } = await env.DB.prepare("SELECT id, pill_id, kind, delta, at, note, updated_at, deleted FROM pills_stock_entries WHERE user_id = ? AND pill_id = ? AND deleted = 0 ORDER BY at DESC").bind(userId, pillId).all<StockRow>();
	return results.map(toStock);
}
