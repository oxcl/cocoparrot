/** The arguments of the search agent's tools, taken from whatever a model wrote. */
import { isoDay, normalize } from "@coco/items";
import type { Parsed } from "./agent";

export interface SearchArgs {
	keywords: string[];
	person: string | null;
	direction: "sent" | "received" | null;
	after: string | null;
	before: string | null;
	unread: boolean;
	in: string | null;
}

/** Plain text on one line: no control or invisible direction characters, spaces collapsed. */
export function clean(text: string, max: number): string {
	const out = text
		.replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029]/g, " ")
		.replace(/[\u202a-\u202e\u2066-\u2069]/g, "")
		.replace(/\s+/g, " ")
		.trim();
	if (out.length <= max) return out;
	const cut = /[\ud800-\udbff]/.test(out[max - 1]!) ? max - 1 : max; // never half a surrogate pair
	return out.slice(0, cut).trimEnd();
}

/** The first of `names` the model used (in any capitalisation) with a value that says something. */
export function pick(args: Record<string, unknown>, ...names: string[]): unknown {
	const entries = Object.entries(args);
	for (const name of names) {
		const found = entries.find(([k]) => k.toLowerCase() === name)?.[1];
		if (found === undefined || found === null || found === "" || found === "null" || found === "none") continue;
		return found;
	}
	return undefined;
}

export function stringList(value: unknown, max: number, separator?: RegExp): string[] | null {
	if (value === undefined) return [];
	const list = Array.isArray(value) ? value : [value];
	if (!list.every((v) => typeof v === "string" || typeof v === "number")) return null;
	const parts = list.flatMap((v) => (separator && !Array.isArray(value) ? String(v).split(separator) : [String(v)]));
	return [...new Set(parts.map((p) => clean(p.replaceAll('"', " "), max)).filter(Boolean))];
}

/** `2026-03-01`, also from `2026/3/1`, a date-time, `2026-03` or `2026`. */
function day(value: unknown): string | null {
	const m = /^(\d{4})(?:[-/.](\d{1,2})(?:[-/.](\d{1,2}))?)?(?:[T ].*)?$/.exec(normalize(String(value)).trim());
	if (!m) return null;
	return isoDay(`${m[1]}-${(m[2] ?? "1").padStart(2, "0")}-${(m[3] ?? "1").padStart(2, "0")}`);
}

const SENT = ["sent", "outgoing", "out", "from me", "by me"];
const RECEIVED = ["received", "incoming", "in", "inbox", "to me"];
const EITHER = ["any", "both", "all", "either"];

export function searchArgs(args: Record<string, unknown>): Parsed<SearchArgs> {
	const no = (error: string): Parsed<SearchArgs> => ({ ok: false, error });
	const keywords = stringList(pick(args, "keywords", "keyword", "query", "queries", "terms", "q", "text"), 100, /\s*(?:,|\||\bOR\b)\s*/);
	if (!keywords) return no('keywords must be a list of words, like ["flight", "ticket"].');

	let person = pick(args, "person", "with", "contact", "sender");
	let direction = pick(args, "direction");
	for (const [key, means] of [["from", "received"], ["to", "sent"]] as const) {
		const value = pick(args, key);
		if (person === undefined && value !== undefined) {
			person = value;
			direction ??= means;
		}
	}
	if (Array.isArray(person) && person.length <= 1) person = person[0];
	if (person !== undefined && typeof person !== "string" && typeof person !== "number") return no("person must be one name, number or e-mail address.");

	const way = direction === undefined ? "" : String(direction).toLowerCase().trim();
	if (way && ![...SENT, ...RECEIVED, ...EITHER].includes(way)) return no('direction must be "sent" or "received" (or left out).');

	const days: (string | null)[] = [];
	for (const [name, ...others] of [["after", "since", "date_from", "start_date"], ["before", "until", "date_to", "end_date"]] as const) {
		const value = pick(args, name!, ...others);
		const found = value === undefined ? null : day(value);
		if (value !== undefined && !found) return no(`${name} must be a date written like 2026-03-01.`);
		days.push(found);
	}
	const [after = null, before = null] = days;
	if (after && before && after >= before) return no(`after (${after}) must be an earlier day than before (${before}); before is not included.`);

	const unread = pick(args, "unread");
	const container = pick(args, "in", "container", "account", "folder", "line");
	return {
		ok: true,
		value: {
			keywords,
			person: person === undefined ? null : clean(String(person).replaceAll('"', " "), 100) || null,
			direction: SENT.includes(way) ? "sent" : RECEIVED.includes(way) ? "received" : null,
			after,
			before,
			unread: unread === true || ["true", "yes", "1"].includes(String(unread).toLowerCase()),
			in: typeof container === "string" ? clean(container, 100) || null : null,
		},
	};
}

/** `m1`, also from `M1`, `[m1]`, `1` or 1. */
export function refOf(value: unknown): string | null {
	const m = /^\W*m?\s*(\d{1,4})\W*$/i.exec(String(value));
	return m ? `m${Number(m[1])}` : null;
}

export interface Choice {
	ref: string;
	preview: string | null;
	highlights: string[];
}

export interface ChoiceArgs {
	results: Choice[];
	/** Refs shown by mistake. */
	remove: string[];
	note: string | null;
}

/** Results of one call: a longer answer would be cut off. */
export const MAX_RESULTS = 20;
export const MAX_PREVIEW = 300;

/** Every ref in a value, also `"m1, m2"`. */
export const refList = (value: unknown): string[] => (stringList(value, 20, /[\s,]+/) ?? []).map(refOf).filter((r): r is string => r !== null);

/** The arguments of `show_results` and `done`, without checking that the refs exist. Entries without a ref are listed in `bad`. */
export function choiceArgs(args: Record<string, unknown>): ChoiceArgs & { bad: string[] } {
	let list = pick(args, "results", "result", "items", "matches", "refs", "ids") ?? (pick(args, "ref", "id") === undefined ? [] : [args]);
	if (typeof list === "string") list = list.split(/[\s,]+/).filter(Boolean);
	if (!Array.isArray(list)) list = [list];
	const results: Choice[] = [];
	const bad: string[] = [];
	for (const entry of list as unknown[]) {
		const fields: Record<string, unknown> = typeof entry === "object" && entry !== null ? (entry as Record<string, unknown>) : { ref: entry };
		const written = pick(fields, "ref", "id", "message");
		const ref = refOf(written);
		if (!ref) {
			bad.push(clean(JSON.stringify(written ?? entry) ?? "", 40));
			continue;
		}
		const preview = pick(fields, "preview", "snippet", "summary");
		results.push({
			ref,
			preview: typeof preview === "string" ? clean(preview, MAX_PREVIEW) || null : null,
			highlights: (stringList(pick(fields, "highlights", "highlight"), 100) ?? []).slice(0, 10),
		});
	}
	const note = pick(args, "note");
	return { results, remove: refList(pick(args, "remove")), note: typeof note === "string" ? clean(note, 300) || null : null, bad };
}
