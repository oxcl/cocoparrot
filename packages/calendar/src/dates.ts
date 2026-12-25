// The calendars every Coco app shares (docs/SHARED.md §7). Two calendars, one model: a date is `{ y, m, d }` in a named
// calendar, and every calendar converts through the *day number* (days since 1970-01-01), so any two calendars convert
// to each other. `android/core/calendar` is the same code in Kotlin; `fixtures/*.json` are the contract both run.
//
// Adding a calendar means adding it to `CALENDARS`, to `daysInMonth`/`isLeap`, to `toDayNumber`/`fromDayNumber` and to
// the month names: nothing else in an app changes.

export const CALENDARS = ["gregorian", "jalali"] as const;
export type Calendar = (typeof CALENDARS)[number];

export const isCalendar = (v: unknown): v is Calendar => CALENDARS.includes(v as Calendar);

/** A date in some calendar (the calendar is kept next to it, never inside). Months and days start at 1. */
export interface CalDate {
	y: number;
	m: number;
	d: number;
}

/** The first occurrence of a yearly date: the date in its own calendar and its day number. */
export interface Occurrence {
	date: CalDate;
	dayNumber: number;
}

const div = (a: number, b: number) => Math.floor(a / b);
const mod = (a: number, b: number) => a - b * div(a, b);

// ---------- Gregorian ----------

const isGregorianLeap = (y: number) => (y % 4 === 0 && y % 100 !== 0) || y % 400 === 0;
const GREGORIAN_DAYS = [31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];

/** Days since 1970-01-01 (Howard Hinnant's civil-days algorithm; works for any year, unlike Date.UTC). */
function gregorianToDays({ y, m, d }: CalDate): number {
	const yy = m <= 2 ? y - 1 : y;
	const era = div(yy, 400);
	const yoe = yy - era * 400;
	const doy = div(153 * (m + (m > 2 ? -3 : 9)) + 2, 5) + d - 1;
	const doe = yoe * 365 + div(yoe, 4) - div(yoe, 100) + doy;
	return era * 146097 + doe - 719468;
}

function gregorianFromDays(days: number): CalDate {
	const z = days + 719468;
	const era = div(z, 146097);
	const doe = z - era * 146097;
	const yoe = div(doe - div(doe, 1460) + div(doe, 36524) - div(doe, 146096), 365);
	const doy = doe - (365 * yoe + div(yoe, 4) - div(yoe, 100));
	const mp = div(5 * doy + 2, 153);
	const d = doy - div(153 * mp + 2, 5) + 1;
	const m = mp < 10 ? mp + 3 : mp - 9;
	return { y: yoe + era * 400 + (m <= 2 ? 1 : 0), m, d };
}

// ---------- Jalali (Solar Hijri, "Shamsi") ----------
// The 33-year arithmetic rule: year y is a leap year when (25y + 11) mod 33 < 8. It agrees with the official Iranian
// calendar for the years in use today (checked against Nowruz 1399–1405 in the fixtures). Months 1–6 have 31 days,
// 7–11 have 30, and Esfand (12) has 29, or 30 in a leap year.

const isJalaliLeap = (y: number) => mod(25 * y + 11, 33) < 8;

/** Leap years among 1 … y-1. */
function jalaliLeapsBefore(y: number): number {
	const n = y - 1;
	let leaps = div(n, 33) * 8;
	for (let k = 1; k <= mod(n, 33); k++) if (isJalaliLeap(k)) leaps++;
	return leaps;
}

/** Days from 1 Farvardin of year 1 to 1 Farvardin of year y. */
const jalaliYearStart = (y: number) => 365 * (y - 1) + jalaliLeapsBefore(y);
const jalaliMonthStart = (m: number) => (m <= 7 ? 31 * (m - 1) : 186 + 30 * (m - 7));

/** 11 Dey 1348 is 1970-01-01. */
const JALALI_EPOCH = -(jalaliYearStart(1348) + jalaliMonthStart(10) + 10);

const jalaliToDays = ({ y, m, d }: CalDate) => JALALI_EPOCH + jalaliYearStart(y) + jalaliMonthStart(m) + d - 1;

function jalaliFromDays(days: number): CalDate {
	const n = days - JALALI_EPOCH;
	let y = div(n, 365.24219) + 1;
	while (jalaliYearStart(y + 1) <= n) y++;
	while (jalaliYearStart(y) > n) y--;
	const doy = n - jalaliYearStart(y);
	if (doy < 186) return { y, m: div(doy, 31) + 1, d: (doy % 31) + 1 };
	const r = doy - 186;
	return { y, m: 7 + div(r, 30), d: (r % 30) + 1 };
}

// ---------- Any calendar ----------

export function isLeap(cal: Calendar, y: number): boolean {
	return cal === "jalali" ? isJalaliLeap(y) : isGregorianLeap(y);
}

export function daysInMonth(cal: Calendar, y: number, m: number): number {
	if (cal === "jalali") return m <= 6 ? 31 : m <= 11 ? 30 : isJalaliLeap(y) ? 30 : 29;
	return m === 2 && isGregorianLeap(y) ? 29 : GREGORIAN_DAYS[m - 1];
}

/** The longest month `m` ever gets (29 February, 30 Esfand): what a yearly date without a year may use. */
export function maxDaysInMonth(cal: Calendar, m: number): number {
	if (cal === "jalali") return m <= 6 ? 31 : 30;
	return m === 2 ? 29 : GREGORIAN_DAYS[m - 1];
}

/** A month and day that exist in some year of the calendar. */
export const validMonthDay = (cal: Calendar, m: number, d: number) =>
	Number.isInteger(m) && Number.isInteger(d) && m >= 1 && m <= 12 && d >= 1 && d <= maxDaysInMonth(cal, m);

/** Days since 1970-01-01 of a date (the date must exist). */
export const toDayNumber = (cal: Calendar, date: CalDate): number => (cal === "jalali" ? jalaliToDays(date) : gregorianToDays(date));

export const fromDayNumber = (cal: Calendar, days: number): CalDate => (cal === "jalali" ? jalaliFromDays(days) : gregorianFromDays(days));

/** The same day written in another calendar. */
export const convert = (date: CalDate, from: Calendar, to: Calendar): CalDate => (from === to ? date : fromDayNumber(to, toDayNumber(from, date)));

/** The day a yearly month/day falls on in `year`: 29 February or 30 Esfand in a year without it moves to the month's last day. */
export function occurrenceIn(cal: Calendar, year: number, m: number, d: number): CalDate {
	return { y: year, m, d: Math.min(d, daysInMonth(cal, year, m)) };
}

/**
 * The first time a yearly date (month/day of `cal`) comes round on or after `today`, a Gregorian date: the day the
 * calendar's own year puts it on, which is a different Gregorian day each year for Jalali.
 */
export function nextOccurrence(cal: Calendar, m: number, d: number, today: CalDate): Occurrence {
	const todayN = toDayNumber("gregorian", today);
	const inCal = fromDayNumber(cal, todayN);
	let date = occurrenceIn(cal, inCal.y, m, d);
	let dayNumber = toDayNumber(cal, date);
	if (dayNumber < todayN) {
		date = occurrenceIn(cal, inCal.y + 1, m, d);
		dayNumber = toDayNumber(cal, date);
	}
	return { date, dayNumber };
}

/** Whole days from the Gregorian date `from` to the day number `dayNumber`. */
export const daysUntil = (from: CalDate, dayNumber: number) => dayNumber - toDayNumber("gregorian", from);

// ---------- Names and text ----------

export type Lang = "en" | "fa";

const MONTH_NAMES: Record<Calendar, Record<Lang, string[]>> = {
	gregorian: {
		en: ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"],
		fa: ["ژانویه", "فوریه", "مارس", "آوریل", "مه", "ژوئن", "ژوئیه", "اوت", "سپتامبر", "اکتبر", "نوامبر", "دسامبر"],
	},
	jalali: {
		en: ["Farvardin", "Ordibehesht", "Khordad", "Tir", "Mordad", "Shahrivar", "Mehr", "Aban", "Azar", "Dey", "Bahman", "Esfand"],
		fa: ["فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور", "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند"],
	},
};

export const monthName = (cal: Calendar, m: number, lang: Lang = "en") => MONTH_NAMES[cal][lang][m - 1];

/** "20 December 2026", "29 Azar 1405"; without the year when `year` is false. */
export const formatDate = (cal: Calendar, date: CalDate, opts: { lang?: Lang; year?: boolean } = {}) =>
	`${date.d} ${monthName(cal, date.m, opts.lang ?? "en")}${opts.year === false ? "" : ` ${date.y}`}`;

/** "2026-12-20" (the date's own numbers, in the calendar they are in). */
export const toIso = ({ y, m, d }: CalDate) => `${String(y).padStart(4, "0")}-${String(m).padStart(2, "0")}-${String(d).padStart(2, "0")}`;

export function parseIso(s: string): CalDate | null {
	const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
	return m ? { y: Number(m[1]), m: Number(m[2]), d: Number(m[3]) } : null;
}
