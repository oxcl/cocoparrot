// Reading what a request says. Every function takes the value and what to call it in the error, and answers the clean
// value or throws a 400 that says what is wrong. Agents read these errors to fix their request, so they are specific.
import { HttpError } from "./lib";

const bad = (message: string) => new HttpError(400, message);

export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** A JSON object with only these fields: a misspelt field is an error, not a silent nothing. */
export function object(v: unknown, what: string, names: readonly string[]): Record<string, unknown> {
	if (!v || typeof v !== "object" || Array.isArray(v)) throw bad(`${what} must be an object`);
	const unknown = Object.keys(v).find((k) => !names.includes(k));
	if (unknown !== undefined) throw bad(`${what} has no field "${unknown.slice(0, 60)}". Its fields are: ${names.join(", ")}`);
	return v as Record<string, unknown>;
}

/** What leaves no mark on a page: spaces, control and formatting characters, emoji variation selectors. */
const UNSEEN = /[\s\p{Cc}\p{Cf}\ufe0e\ufe0f]/gu;

/** Text without the space around it; undefined and null are "", and so is text in which nothing can be seen. */
export function text(v: unknown, what: string, max: number): string {
	if (v === undefined || v === null) return "";
	if (typeof v !== "string") throw bad(`${what} must be text`);
	const s = v.trim();
	if (s.length > max) throw bad(`${what} is too long: ${s.length} characters, at most ${max}`);
	return s.replace(UNSEEN, "") ? s : "";
}

export function requiredText(v: unknown, what: string, max: number): string {
	const s = text(v, what, max);
	if (!s) throw bad(`${what} is missing`);
	return s;
}

/** Text on a single line. */
export function oneLine(v: unknown, what: string, max: number): string {
	const s = requiredText(v, what, max);
	if (/[\r\n]/.test(s)) throw bad(`${what} must be one line`);
	return s;
}

export function oneOf<T extends string>(v: unknown, what: string, values: readonly T[]): T {
	if (!values.includes(v as T)) throw bad(`${what} must be one of: ${values.join(", ")}`);
	return v as T;
}

export function list<T>(v: unknown, what: string, max: number, each: (item: unknown, what: string) => T): T[] {
	if (!Array.isArray(v)) throw bad(`${what} must be a list`);
	if (v.length > max) throw bad(`${what} has ${v.length} items, at most ${max}`);
	return v.map((item, i) => each(item, `${what}[${i}]`));
}

/** Short texts (skills, roles, countries): blanks and repeats are dropped. */
export const texts = (v: unknown, what: string, max: number, maxLength: number): string[] => [
	...new Set(list(v, what, max, (item, w) => text(item, w, maxLength)).filter(Boolean)),
];

export function uuid(v: unknown, what: string): string {
	if (typeof v !== "string" || !UUID.test(v)) throw bad(`${what} must be a UUID in lower case`);
	return v;
}

/** An http(s) address, kept as written. */
/** A mail address, also as `mailto:`; "" for none. */
export function mailAddress(v: unknown, what: string): string {
	const said = text(v, what, 320).replace(/^mailto:/i, "");
	if (said && !isMailAddress(said)) throw new HttpError(400, `${what} must be a mail address like jobs@example.com`);
	return said;
}
export const isMailAddress = (said: string): boolean => /^[^\s@/:,;<>?&]+@[^\s@/:,;<>?&]+\.[^\s@/:,;<>?&]+$/.test(said);

export function url(v: unknown, what: string): string {
	const s = requiredText(v, what, 2000);
	if (!URL.canParse(s) || !/^https?:$/.test(new URL(s).protocol)) throw bad(`${what} must be a web address starting with https:// or http://`);
	return s;
}

export interface Link {
	label: string;
	url: string;
}

export const links = (v: unknown, what: string): Link[] =>
	list(v, what, 20, (item, w) => {
		const l = object(item, w, ["label", "url"]);
		return { label: text(l.label, `${w}.label`, 100), url: url(l.url, `${w}.url`) };
	});

export const LINK_KINDS = ["source", "live", "other"] as const;
/** A link of a project says what it leads to: its code, the running thing, or something else. */
export type KindLink = Link & { kind?: (typeof LINK_KINDS)[number] };

export const kindLinks = (v: unknown, what: string): KindLink[] =>
	list(v, what, 20, (item, w) => {
		const { kind, ...link } = object(item, w, ["label", "url", "kind"]);
		return { ...links([link], what)[0], ...(kind !== undefined && kind !== null && { kind: oneOf(kind, `${w}.kind`, LINK_KINDS) }) };
	});

/** YYYY-MM */
export function month(v: unknown, what: string): string {
	if (typeof v !== "string" || !/^(19|20)\d\d-(0[1-9]|1[0-2])$/.test(v)) throw bad(`${what} must be a month like 2026-09`);
	return v;
}

/** A month, or only its year where nobody knows more. */
export function monthOrYear(v: unknown, what: string): string {
	if (typeof v !== "string" || !/^(19|20)\d\d(-(0[1-9]|1[0-2]))?$/.test(v)) throw bad(`${what} must be a month like 2026-09 or a year like 2026`);
	return v;
}

/** YYYY-MM-DD, a day that exists */
export function date(v: unknown, what: string): string {
	if (typeof v !== "string" || !/^(19|20)\d\d-\d\d-\d\d$/.test(v) || Number.isNaN(Date.parse(v)) || new Date(v).toISOString().slice(0, 10) !== v) {
		throw bad(`${what} must be a date like 2026-09-30`);
	}
	return v;
}

export function number(v: unknown, what: string, min: number, max: number, whole = false): number {
	if (typeof v !== "number" || !(v >= min && v <= max) || (whole && !Number.isInteger(v))) throw bad(`${what} must be a ${whole ? "whole " : ""}number from ${min} to ${max}`);
	return v;
}

/** A moment in milliseconds. */
export const moment = (v: unknown, what: string): number => number(v, what, 0, 8e15, true);

export function yesNo(v: unknown, what: string): boolean {
	if (typeof v !== "boolean") throw new HttpError(400, `${what} must be true or false`);
	return v;
}
