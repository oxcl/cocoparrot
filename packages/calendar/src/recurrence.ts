// Repeating events (docs/calendar/API.md "Repeating"): RFC 5545 rules, and RFC 7529's RSCALE=PERSIAN for rules counted in
// Shamsi months and years. A rule works on local dates only, as day numbers; zones.ts and occurrences.ts add the time.
// `android/core/calendar` Recurrence.kt is the same code in Kotlin; fixtures/recurrence.json is the contract both run.
import { convert, daysInMonth, formatDate, fromDayNumber, monthName, parseIso, toDayNumber, type Calendar } from "./dates";
import { epochToZoned, zonedToEpoch } from "./zones";

export const FREQS = ["DAILY", "WEEKLY", "MONTHLY", "YEARLY"] as const;
export type Freq = (typeof FREQS)[number];

/** A weekday (Monday = 0 … Sunday = 6); `n` is which one in the month or year (-1 = the last), 0 = every one. */
export interface RuleDay {
	day: number;
	n: number;
}

export interface Rule {
	freq: Freq;
	interval: number;
	count: number | null;
	/** The last date or local time: "YYYY-MM-DD", "YYYY-MM-DDTHH:MM", or the same with "Z" when the rule had it in UTC (see `localRule`). */
	until: string | null;
	byDay: RuleDay[];
	byMonthDay: number[];
	/** Months of `calendar`. */
	byMonth: number[];
	bySetPos: number[];
	/** The day weeks start on, Monday = 0. */
	wkst: number;
	/** The calendar whose months and years the rule counts. */
	calendar: Calendar;
	/** What happens to a day a month doesn't have: left out, or the month's last day. */
	skip: "omit" | "backward";
}

const DAY_CODES = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"];

/** A rule with nothing but its frequency, to build one from. */
export const newRule = (freq: Freq, parts: Partial<Rule> = {}): Rule => ({
	freq,
	interval: 1,
	count: null,
	until: null,
	byDay: [],
	byMonthDay: [],
	byMonth: [],
	bySetPos: [],
	wkst: 0,
	calendar: "gregorian",
	skip: "omit",
	...parts,
});

const mod = (a: number, b: number) => ((a % b) + b) % b;

/** The weekday of a day number, Monday = 0 … Sunday = 6 (1970-01-01 was a Thursday). */
export const weekday = (dayNumber: number) => mod(dayNumber + 3, 7);

/** The day number of an event's `start` (a date or a local time). */
export function dayOf(local: string): number {
	const date = parseIso(local.slice(0, 10));
	if (!date) throw new RangeError(`Not a local date: ${local}`);
	return toDayNumber("gregorian", date);
}

// ---------- Text <-> rule ----------

const MAX_TEXT = 2000;

/** Whole numbers from ±1 to ±max, sorted and without doubles; null when one isn't. */
function numbers(value: string, max: number, negative: boolean): number[] | null {
	const out = new Set<number>();
	for (const part of value.split(",")) {
		if (!/^[+-]?\d{1,3}$/.test(part)) return null;
		const n = Number(part);
		if (n === 0 || Math.abs(n) > max || (n < 0 && !negative)) return null;
		out.add(n);
	}
	return [...out].sort((a, b) => a - b);
}

function ruleDays(value: string): RuleDay[] | null {
	const out = new Map<string, RuleDay>();
	for (const part of value.split(",")) {
		const m = /^([+-]?\d{1,2})?(MO|TU|WE|TH|FR|SA|SU)$/.exec(part);
		if (!m) return null;
		const n = m[1] === undefined ? 0 : Number(m[1]);
		if (m[1] !== undefined && (n === 0 || Math.abs(n) > 53)) return null;
		out.set(`${n}${m[2]}`, { n, day: DAY_CODES.indexOf(m[2]) });
	}
	return [...out.values()].sort((a, b) => a.n - b.n || a.day - b.day);
}

function untilText(value: string): string | null {
	const m = /^(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2})\d{2}(Z?))?$/.exec(value);
	if (!m) return null;
	const [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])];
	if (mo < 1 || mo > 12 || d < 1 || d > daysInMonth("gregorian", y, mo)) return null;
	const date = `${m[1]}-${m[2]}-${m[3]}`;
	if (m[4] === undefined) return date;
	// Seconds are dropped: events start on whole minutes, so 09:59:59 and 09:59 let the same ones through.
	return Number(m[4]) > 23 || Number(m[5]) > 59 ? null : `${date}T${m[4]}:${m[5]}${m[6]}`;
}

/** The rule, or why it can't be used, as a short English text. */
function readRule(text: string): Rule | string {
	if (text.length > MAX_TEXT) return "it is too long";
	const parts = new Map<string, string>();
	for (const part of text.trim().toUpperCase().replace(/^RRULE:/, "").split(";")) {
		if (!part) continue;
		const eq = part.indexOf("=");
		const name = part.slice(0, eq);
		if (eq < 1 || parts.has(name)) return `"${part.slice(0, 40)}" can't be read`;
		parts.set(name, part.slice(eq + 1));
	}
	const freq = parts.get("FREQ") as Freq | undefined;
	if (!freq) return "it has no FREQ";
	if (!FREQS.includes(freq)) return `FREQ=${freq.slice(0, 20)} is not supported`;
	const rule = newRule(freq);
	for (const [name, value] of parts) {
		let ok = true;
		if (name === "FREQ") continue;
		else if (name === "INTERVAL" || name === "COUNT") {
			ok = /^\d{1,6}$/.test(value) && Number(value) > 0;
			rule[name === "COUNT" ? "count" : "interval"] = Number(value);
		} else if (name === "UNTIL") ok = (rule.until = untilText(value)) !== null;
		else if (name === "BYDAY") ok = (rule.byDay = ruleDays(value) ?? []).length > 0;
		else if (name === "BYMONTHDAY") ok = (rule.byMonthDay = numbers(value, 31, true) ?? []).length > 0;
		else if (name === "BYMONTH") ok = (rule.byMonth = numbers(value, 12, false) ?? []).length > 0;
		else if (name === "BYSETPOS") ok = (rule.bySetPos = numbers(value, 366, true) ?? []).length > 0;
		else if (name === "WKST") ok = (rule.wkst = DAY_CODES.indexOf(value)) >= 0;
		else if (name === "RSCALE") {
			ok = value === "PERSIAN" || value === "GREGORIAN";
			rule.calendar = value === "PERSIAN" ? "jalali" : "gregorian";
		} else if (name === "SKIP") {
			ok = value === "OMIT" || value === "BACKWARD";
			rule.skip = value === "BACKWARD" ? "backward" : "omit";
		} else return `${name.slice(0, 20)} is not supported`;
		if (!ok) return `${name}=${value.slice(0, 40)} is not supported`;
	}
	if (rule.count !== null && rule.until !== null) return "it has both COUNT and UNTIL";
	if (freq === "WEEKLY" && rule.byMonthDay.length) return "BYMONTHDAY can't be used in a weekly rule";
	if ((freq === "WEEKLY" || freq === "DAILY") && rule.byDay.some((d) => d.n !== 0)) return "BYDAY can't count weekdays in a daily or weekly rule";
	return rule;
}

/** An `rrule` text (with or without "RRULE:"), or null when it is wrong or uses something unsupported. */
export function parseRule(text: string): Rule | null {
	const rule = readRule(text);
	return typeof rule === "string" ? null : rule;
}

/** Why `parseRule` gives null ("BYHOUR is not supported"); null for a rule that works. */
export function ruleProblem(text: string): string | null {
	const rule = readRule(text);
	return typeof rule === "string" ? rule : null;
}

/** The rule as text, without "RRULE:". Always the same for the same rule; RFC 7529 allows SKIP only next to RSCALE. */
export function formatRule(rule: Rule): string {
	const out: string[] = [];
	if (rule.calendar === "jalali") out.push("RSCALE=PERSIAN");
	else if (rule.skip === "backward") out.push("RSCALE=GREGORIAN");
	out.push(`FREQ=${rule.freq}`);
	if (rule.skip === "backward") out.push("SKIP=BACKWARD");
	if (rule.interval !== 1) out.push(`INTERVAL=${rule.interval}`);
	if (rule.count !== null) out.push(`COUNT=${rule.count}`);
	if (rule.until !== null) out.push(`UNTIL=${rule.until.replace(/[-:]/g, "").replace(/T\d{4}/, "$&00")}`);
	if (rule.byMonth.length) out.push(`BYMONTH=${rule.byMonth.join(",")}`);
	if (rule.byMonthDay.length) out.push(`BYMONTHDAY=${rule.byMonthDay.join(",")}`);
	if (rule.byDay.length) out.push(`BYDAY=${rule.byDay.map((d) => `${d.n || ""}${DAY_CODES[d.day]}`).join(",")}`);
	if (rule.bySetPos.length) out.push(`BYSETPOS=${rule.bySetPos.join(",")}`);
	if (rule.wkst !== 0) out.push(`WKST=${DAY_CODES[rule.wkst]}`);
	return out.join(";");
}

/** The rule with a UTC `until` turned into the event's local time (its date as written for an all-day event, whose `timeZone` is null). */
export function localRule(rule: Rule, timeZone: string | null): Rule {
	if (!rule.until || rule.until.length === 10) return rule;
	if (timeZone === null) return { ...rule, until: rule.until.slice(0, 10) };
	if (!rule.until.endsWith("Z")) return rule;
	return { ...rule, until: epochToZoned(zonedToEpoch(rule.until.slice(0, 16), "UTC"), timeZone) };
}

// ---------- Expanding ----------

/** 9999-12-31: nothing repeats beyond it. */
const MAX_DAY = 2932896;
/** A rule that matched nothing in this many periods in a row (30 February) never will. */
const MAX_EMPTY = 20_000;

/** One step of a rule: the day period `k` begins on, the days it gives (sorted), and the period a later day is in. */
interface Periods {
	begin(k: number): number;
	days(k: number): number[];
	index(day: number): number;
}

/** Is `day` one of the rule's weekdays, counted within [lo, hi] (its month or year)? */
const onRuleDay = (rule: Rule, day: number, lo: number, hi: number) =>
	rule.byDay.some(
		(b) => b.day === weekday(day) && (b.n === 0 || (b.n > 0 ? Math.floor((day - lo) / 7) + 1 === b.n : Math.floor((hi - day) / 7) + 1 === -b.n)),
	);

function periodsOf(rule: Rule, first: number): Periods {
	const { calendar: cal, interval, byDay, byMonth, byMonthDay } = rule;
	const start = fromDayNumber(cal, first);
	const inMonth = (m: number) => !byMonth.length || byMonth.includes(m);

	if (rule.freq === "DAILY") {
		return {
			begin: (k) => first + k * interval,
			index: (day) => Math.floor((day - first) / interval),
			days(k) {
				const day = first + k * interval;
				const { y, m, d } = fromDayNumber(cal, day);
				const ok =
					inMonth(m) &&
					(!byMonthDay.length || byMonthDay.includes(d) || byMonthDay.includes(d - daysInMonth(cal, y, m) - 1)) &&
					(!byDay.length || onRuleDay(rule, day, day, day));
				return ok ? [day] : [];
			},
		};
	}

	if (rule.freq === "WEEKLY") {
		const week = first - mod(weekday(first) - rule.wkst, 7);
		const offsets = (byDay.length ? byDay.map((b) => b.day) : [weekday(first)]).map((d) => mod(d - rule.wkst, 7)).sort((a, b) => a - b);
		const begin = (k: number) => week + 7 * k * interval;
		return {
			begin,
			index: (day) => Math.floor((day - week) / (7 * interval)),
			days: (k) => offsets.map((o) => begin(k) + o).filter((day) => inMonth(fromDayNumber(cal, day).m)),
		};
	}

	/** The days of a month before BYDAY has its say. */
	const monthDays = (y: number, m: number): number[] => {
		const len = daysInMonth(cal, y, m);
		const one = toDayNumber(cal, { y, m, d: 1 });
		if (!byMonthDay.length && byDay.length) return Array.from({ length: len }, (_, i) => one + i);
		const out = new Set<number>();
		for (const n of byMonthDay.length ? byMonthDay : [start.d]) {
			const d = n < 0 ? len + n + 1 : n > len && rule.skip === "backward" ? len : n;
			if (d >= 1 && d <= len) out.add(one + d - 1);
		}
		return [...out];
	};
	const onDays = (days: number[], lo: number, hi: number) => (byDay.length ? days.filter((day) => onRuleDay(rule, day, lo, hi)) : days);
	const ofMonth = (y: number, m: number) => {
		const lo = toDayNumber(cal, { y, m, d: 1 });
		return onDays(monthDays(y, m), lo, lo + daysInMonth(cal, y, m) - 1);
	};

	if (rule.freq === "MONTHLY") {
		const base = start.y * 12 + start.m - 1;
		const at = (k: number) => ({ y: Math.floor((base + k * interval) / 12), m: mod(base + k * interval, 12) + 1 });
		return {
			begin: (k) => toDayNumber(cal, { ...at(k), d: 1 }),
			index(day) {
				const { y, m } = fromDayNumber(cal, day);
				return Math.floor((y * 12 + m - 1 - base) / interval);
			},
			days(k) {
				const { y, m } = at(k);
				return inMonth(m) ? ofMonth(y, m).sort((a, b) => a - b) : [];
			},
		};
	}

	const begin = (k: number) => toDayNumber(cal, { y: start.y + k * interval, m: 1, d: 1 });
	return {
		begin,
		index: (day) => Math.floor((fromDayNumber(cal, day).y - start.y) / interval),
		days(k) {
			const y = start.y + k * interval;
			let days: number[];
			if (byMonth.length) days = byMonth.flatMap((m) => ofMonth(y, m));
			else if (!byMonthDay.length && !byDay.length) days = ofMonth(y, start.m);
			else {
				// Without BYMONTH, "20MO" is the 20th Monday of the year.
				const all = Array.from({ length: 12 }, (_, i) => monthDays(y, i + 1)).flat();
				days = onDays(all, begin(k), toDayNumber(cal, { y: y + 1, m: 1, d: 1 }) - 1);
			}
			return days.sort((a, b) => a - b);
		},
	};
}

/**
 * The days a rule gives from `from` to before `to` (day numbers), in order, at most `limit`. `start` is the event's
 * start (a date or local time): always the first occurrence, whether the rule matches it or not. `until` is read as
 * local time (see `localRule`). Lazy, and ends by itself: a far window is reached at once unless the rule has a COUNT,
 * and a rule that never matches gives up.
 */
export function* expand(rule: Rule, start: string, from = -Infinity, to = Infinity, limit = Infinity): Generator<number, void> {
	const first = dayOf(start);
	let last = Math.min(to - 1, MAX_DAY);
	if (first > last || limit < 1) return;
	let given = 0;
	if (first >= from) {
		yield first;
		if (++given >= limit) return;
	}
	if (rule.until) {
		const untilTime = rule.until.slice(11, 16);
		const past = untilTime !== "" && start.length > 10 && start.slice(11, 16) > untilTime;
		last = Math.min(last, dayOf(rule.until) - (past ? 1 : 0));
	}
	let left = (rule.count ?? Infinity) - 1;
	const periods = periodsOf(rule, first);
	let empty = 0;
	// A window beyond the last day has nothing in it: no need to compute where it begins.
	if (from > last) return;
	for (let k = rule.count === null ? periods.index(Math.max(from, first)) : 0; periods.begin(k) <= last && empty < MAX_EMPTY; k++) {
		let days = periods.days(k);
		if (rule.bySetPos.length) days = days.filter((_, i) => rule.bySetPos.includes(i + 1) || rule.bySetPos.includes(i - days.length));
		empty++;
		for (const day of days) {
			if (day <= first) continue;
			if (day > last || left < 1) return;
			left--;
			empty = 0;
			if (day < from) continue;
			yield day;
			if (++given >= limit) return;
		}
	}
}

// ---------- As text ----------

const DAY_NAMES = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

function ordinal(n: number): string {
	if (n < 0) return n === -1 ? "last" : `${ordinal(-n)} last`;
	const tens = n % 100;
	const suffix = tens >= 11 && tens <= 13 ? "th" : (["th", "st", "nd", "rd"][n % 10] ?? "th");
	return `${n}${suffix}`;
}

const isWorkWeek = (days: RuleDay[]) => days.length === 5 && days.every((d) => d.n === 0 && d.day < 5);

/** Month `m` at its shortest: 28 for February, 29 for Esfand. */
const shortest = (cal: Calendar, m: number) => daysInMonth(cal, cal === "jalali" ? 1404 : 2025, m);

/**
 * The rule in short English: "Every 2 weeks on Mon, Wed", "Every year on 1 Farvardin (Shamsi), until 3 May 2027 ·
 * 13 Ordibehesht 1406". `start` (the event's) fills in the day a rule like FREQ=MONTHLY leaves to it.
 */
export function describeRule(rule: Rule, start?: string): string {
	const { calendar: cal, freq, byMonth, byMonthDay, byDay } = rule;
	const first = start === undefined ? null : fromDayNumber(cal, dayOf(start));
	const unit = { DAILY: "day", WEEKLY: "week", MONTHLY: "month", YEARLY: "year" }[freq];
	const months = byMonth.map((m) => monthName(cal, m)).join(", ");
	const sorted = [...byDay].sort((a, b) => a.n - b.n || mod(a.day - rule.wkst, 7) - mod(b.day - rule.wkst, 7));
	const dayNames = sorted.map((d) => (d.n ? `${ordinal(d.n)} ` : "") + DAY_NAMES[d.day]).join(", ");
	let text = rule.interval === 1 ? `Every ${unit}` : `Every ${rule.interval} ${unit}s`;

	if (freq === "DAILY") {
		if (byDay.length) text += ` on ${dayNames}`;
		if (byMonthDay.length) text += ` on the ${byMonthDay.map((d) => (d < 0 ? `${ordinal(d)} day` : ordinal(d))).join(", ")}`;
		if (months) text += ` in ${months}`;
	} else if (freq === "WEEKLY") {
		if (isWorkWeek(byDay) && rule.interval === 1) text = "Every weekday (Mon–Fri)";
		else if (byDay.length) text += ` on ${dayNames}`;
		else if (start !== undefined) text += ` on ${DAY_NAMES[weekday(dayOf(start))]}`;
		if (months) text += ` in ${months}`;
	} else {
		const monthDays = byMonthDay.length || byDay.length || !first ? byMonthDay : [first.d];
		// The months a yearly rule names, itself or through its start.
		const named = byMonth.length || freq === "MONTHLY" || byMonthDay.length || byDay.length || !first ? byMonth : [first.m];
		const positions = rule.bySetPos.map(ordinal).join(", ");
		if (monthDays.length) {
			if (freq === "YEARLY" && named.length && !positions && monthDays.every((d) => d > 0) && monthDays.length * named.length <= 6)
				text += ` on ${named.flatMap((m) => monthDays.map((d) => `${d} ${monthName(cal, m)}`)).join(", ")}`;
			else {
				text += ` on the ${positions && `${positions} of the `}${monthDays.map((d) => (d < 0 ? `${ordinal(d)} day` : ordinal(d))).join(", ")}`;
				if (freq === "YEARLY") text += ` of ${months || "every month"}`;
				else if (months) text += ` in ${months}`;
			}
			const shortestMonth = Math.min(...(named.length ? named : [2, 12]).map((m) => shortest(cal, m)));
			if (rule.skip === "backward" && monthDays.some((d) => d > shortestMonth)) text += " or the last day";
			if (byDay.length) text += `, when it is ${dayNames}`;
		} else if (byDay.length) {
			const plain = byDay.every((d) => d.n === 0);
			if (positions) text += ` on the ${positions} ${isWorkWeek(byDay) ? "weekday" : plain && byDay.length === 7 ? "day" : `of ${dayNames}`}`;
			else text += plain ? ` on ${dayNames}` : ` on the ${dayNames}`;
			if (freq === "MONTHLY") text += months && ` in ${months}`;
			else if (months) text += plain && !positions ? ` in ${months}` : ` of ${months}`;
			else if (!plain || positions) text += " of the year";
		} else if (months) text += ` in ${months}`;
	}
	if (cal === "jalali" && (freq === "MONTHLY" || freq === "YEARLY" || months)) text += " (Shamsi)";
	if (rule.count !== null) text += rule.count === 1 ? ", once" : `, ${rule.count} times`;
	if (rule.until) {
		const date = parseIso(rule.until.slice(0, 10))!;
		const both = [formatDate("gregorian", date), formatDate("jalali", convert(date, "gregorian", "jalali"))];
		text += `, until ${(cal === "jalali" ? both.reverse() : both).join(" · ")}`;
	}
	return text;
}

// ---------- Presets ----------

export type PresetId =
	| "daily"
	| "weekly"
	| "weekdays"
	| "monthly"
	| "monthlyWeekday"
	| "monthlyLastWeekday"
	| "monthlyShamsi"
	| "yearly"
	| "yearlyShamsi";

export interface RulePreset {
	id: PresetId;
	/** For the event's `rrule`. */
	rrule: string;
	text: string;
}

/**
 * The usual ways to repeat an event that starts on `start`, in the order to show them. A day that some months don't have
 * (31, 29 February, 30 Esfand) falls back to the month's last day.
 */
export function rulePresets(start: string): RulePreset[] {
	const n = dayOf(start);
	const g = fromDayNumber("gregorian", n);
	const j = fromDayNumber("jalali", n);
	const day = weekday(n);
	const nth = Math.ceil(g.d / 7);
	const out: RulePreset[] = [];
	const add = (id: PresetId, freq: Freq, parts: Partial<Rule>) => {
		const rule = newRule(freq, parts);
		out.push({ id, rrule: formatRule(rule), text: describeRule(rule) });
	};
	const skip = (tooLong: boolean) => (tooLong ? ("backward" as const) : ("omit" as const));
	add("daily", "DAILY", {});
	add("weekly", "WEEKLY", { byDay: [{ day, n: 0 }] });
	if (day < 5) add("weekdays", "WEEKLY", { byDay: [0, 1, 2, 3, 4].map((d) => ({ day: d, n: 0 })) });
	add("monthly", "MONTHLY", { byMonthDay: [g.d], skip: skip(g.d > 28) });
	if (nth < 5) add("monthlyWeekday", "MONTHLY", { byDay: [{ day, n: nth }] });
	if (g.d + 7 > daysInMonth("gregorian", g.y, g.m)) add("monthlyLastWeekday", "MONTHLY", { byDay: [{ day, n: -1 }] });
	add("monthlyShamsi", "MONTHLY", { calendar: "jalali", byMonthDay: [j.d], skip: skip(j.d > 29) });
	add("yearly", "YEARLY", { byMonth: [g.m], byMonthDay: [g.d], skip: skip(g.d > shortest("gregorian", g.m)) });
	add("yearlyShamsi", "YEARLY", { calendar: "jalali", byMonth: [j.m], byMonthDay: [j.d], skip: skip(j.d > shortest("jalali", j.m)) });
	return out;
}
