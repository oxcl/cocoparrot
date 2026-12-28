// Generated from packages/web-ui/src/search-filters.ts (packages/web-ui/test/mail-shared.test.ts). Don't edit.
/**
 * The filters of a web search, kept apart from the typed words and combined with them into one wire query
 * (docs/SHARED.md §2). Pure code: messenger renders its chips with it on the server, and Mail's static page runs the same
 * file in the browser (test/mail-shared.test.ts writes it to workers/mail/public/shared/).
 */
import { convert, daysInMonth, formatDate, fromDayNumber, parseIso, toDayNumber, toIso,                             } from "../calendar.js";
import { formatQuery, parse } from "./query.js";

export const DATE_PRESETS = [
	["today", "Today"],
	["7d", "Last 7 days"],
	["30d", "Last 30 days"],
	["year", "This year"],
]         ;

                                                                          

                          
	                 
	                                                                                     
	             
	              
	                                                  
	             
	                             
	                
 

export const NO_FILTERS          = { date: "", from: "", until: "", with: "", is: "", unread: false };

export const hasFilters = (f         ) => Boolean(f.date || f.with || f.is || f.unread);

const exists = (cal          , d         ) => d.y > 0 && d.m >= 1 && d.m <= 12 && d.d >= 1 && d.d <= daysInMonth(cal, d.y, d.m);

const day = (value               )         => {
	const d = value ? parseIso(value) : null;
	return d && exists("gregorian", d) ? value  : "";
};

/** A Shamsi day from the three fields `<prefix>y/m/d`; a day past the month's end is its last one. */
function jalaliDay(p                 , prefix        )         {
	const [y, m, d] = ["y", "m", "d"].map((k) => Math.trunc(Number(p.get(prefix + k))));
	if (!(y  > 1200 && y  < 1600 && m  >= 1 && m  <= 12 && d  >= 1)) return "";
	return toIso(convert({ y: y , m: m , d: Math.min(d , daysInMonth("jalali", y , m )) }, "jalali", "gregorian"));
}

/** The filters in a page's parameters: `date`, `from`, `until`, `with`, `is`, `unread`; unusable values are ignored. */
export function readFilters(p                 )          {
	const date = p.get("date") ?? "";
	const jalali = p.get("cal") === "jalali";
	let from = jalali ? jalaliDay(p, "s") : day(p.get("from"));
	let until = jalali ? jalaliDay(p, "e") : day(p.get("until"));
	if (from && until && from > until) [from, until] = [until, from];
	const preset = DATE_PRESETS.some(([id]) => id === date);
	const is = p.get("is");
	return {
		date: preset ? (date              ) : date === "custom" && (from || until) ? "custom" : "",
		from: date === "custom" ? from : "",
		until: date === "custom" ? until : "",
		with: (p.get("with") ?? "").trim().slice(0, 200),
		is: is === "sent" || is === "received" ? is : "",
		unread: p.get("unread") === "1",
	};
}

/** The same filters as parameters (the shortest form). */
export function filterParams(f         )                         {
	const all                         = { date: f.date, from: f.from, until: f.until, with: f.with, is: f.is, unread: f.unread ? "1" : "" };
	return Object.fromEntries(Object.entries(all).filter(([, v]) => v));
}

/** Today in `tz`. */
export function today(tz        , now = new Date())          {
	return parseIso(new Intl.DateTimeFormat("en-CA", { timeZone: tz, year: "numeric", month: "2-digit", day: "2-digit" }).format(now)) ;
}

const shift = (date         , days        ) => fromDayNumber("gregorian", toDayNumber("gregorian", date) + days);

/** What `after:` and `before:` of the query are: `before` is the first day no longer included. */
function range(f         , now         )                                                  {
	if (f.date === "custom") return { after: f.from || null, before: f.until ? toIso(shift(parseIso(f.until) , 1)) : null };
	if (!f.date) return { after: null, before: null };
	const first = f.date === "today" ? now : f.date === "year" ? { y: now.y, m: 1, d: 1 } : shift(now, f.date === "7d" ? -6 : -29);
	return { after: toIso(first), before: null };
}

/** The one place where the typed words and the chips become the query the server reads. */
export function wireQuery(typed        , f         , now         )         {
	const chips = parse("");
	if (f.with) chips.with = [f.with];
	chips.sent = f.is === "sent";
	chips.received = f.is === "received";
	chips.unread = f.unread;
	Object.assign(chips, range(f, now));
	return `${typed.trim()} ${formatQuery(chips)}`.trim();
}

/** "1 October 2026 – 5 October 2026 · 9 Mehr 1405 – 13 Mehr 1405", as short as stays clear: every date in both calendars. */
function rangeLabel(from        , until        )         {
	const half = (cal          ) => {
		const [a, b] = [from, until].map((iso) => (iso ? convert(parseIso(iso) , "gregorian", cal) : null));
		if (!a || !b) return formatDate(cal, (a ?? b) );
		if (from === until) return formatDate(cal, a);
		return `${a.y === b.y && a.m === b.m ? a.d : formatDate(cal, a, { year: a.y !== b.y })} – ${formatDate(cal, b)}`;
	};
	const open = !from ? "Until " : !until ? "From " : "";
	return `${open}${half("gregorian")} · ${half("jalali")}`;
}

/** What the date chip says. */
export function dateLabel(f         )         {
	if (f.date === "custom") return rangeLabel(f.from, f.until);
	return DATE_PRESETS.find(([id]) => id === f.date)?.[1] ?? "Date";
}
