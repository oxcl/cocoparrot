// The `data` of an entry: which fields each type has, and what they may hold.
import { HttpError } from "../lib";
import type { Fields } from "../target";
import { date, kindLinks, month, monthOrYear, number, object, oneOf, requiredText, text, texts, url } from "../validation";

export const ENTRY_TYPES = ["job", "volunteer", "project", "education", "writing"] as const;
export type EntryType = (typeof ENTRY_TYPES)[number];

type Reader = (v: unknown, what: string) => unknown;
const short: Reader = (v, what) => text(v, what, 200);
const paragraph: Reader = (v, what) => text(v, what, 3000);
const names: Reader = (v, what) => texts(v, what, 60, 100);
/** A picture for the website, which has to be able to load it. */
const logo: Reader = (v, what) => {
	const address = url(v, what);
	if (!address.startsWith("https://")) throw new HttpError(400, `${what} must begin with https://`);
	return address;
};

const work: Record<string, Reader> = {
	organization: short,
	title: short,
	about: short,
	summary: paragraph,
	start: month,
	end: month,
	weeklyHours: (v, what) => number(v, what, 0, 168),
	location: short,
	reference: (v, what) => text(v, what, 500),
	logo,
};

/** The first field of each is the one it can't do without. */
const FIELDS: Record<EntryType, Record<string, Reader>> = {
	job: work,
	volunteer: work,
	project: {
		title: short,
		status: (v, what) => oneOf(v, what, ["idea", "in_progress", "shipped"]),
		summary: paragraph,
		note: short,
		tags: names,
		links: kindLinks,
		users: (v, what) => text(v, what, 500),
		logo,
	},
	education: {
		degree: short,
		field: short,
		school: short,
		location: short,
		start: monthOrYear,
		end: monthOrYear,
		certificate: (v, what) => oneOf(v, what, ["none", "expected", "received"]),
		notes: paragraph,
		coursework: names,
		logo,
	},
	writing: { title: short, link: url, date, logo },
};

export const dataFields = (type: EntryType): string[] => Object.keys(FIELDS[type]);
/** Every field some type has. No name means two things. */
export const ALL_DATA_FIELDS = [...new Set(ENTRY_TYPES.flatMap(dataFields))];

const empty = (v: unknown) => v === undefined || v === null || v === "" || (Array.isArray(v) && !v.length);

/** The set fields of `raw`; null, "" and an empty list are "not set". */
export function readData(type: EntryType, raw: unknown): Fields {
	const fields = FIELDS[type];
	const given = object(raw, `The data of the type ${type}`, Object.keys(fields));
	const out: Fields = {};
	for (const [name, read] of Object.entries(fields)) {
		const value = empty(given[name]) ? undefined : read(given[name], name);
		if (!empty(value)) out[name] = value;
	}
	requiredText(out[Object.keys(fields)[0]], Object.keys(fields)[0], 200);
	const [start, end] = [out.start, out.end].map((v) => String(v ?? ""));
	// 2026-09 isn't after 2026.
	if (start && end && start.slice(0, end.length) > end) throw new HttpError(400, "end is before start");
	return out;
}

/** How an entry is called where there is no room for more. */
export function entryTitle(type: EntryType, data: Fields): string {
	const parts = type === "education" ? [data.degree, data.school] : type === "job" || type === "volunteer" ? [data.title, data.organization] : [data.title];
	return parts.filter(Boolean).join(", ");
}
