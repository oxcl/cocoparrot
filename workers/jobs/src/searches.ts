// The searches: each says one thing to look for ("IT jobs in Germany") and can be switched off or deleted on its own.
import type { Caller } from "./caller";
import { add, edit, once, remove } from "./change";
import { insert } from "./db";
import { HttpError, now, type AppEnv } from "./lib";
import { requestedId, usedId } from "./profile/ids";
import { deleted, json, plain, type Fields, type Target } from "./target";
import { number, object, oneOf, text, texts, yesNo } from "./validation";

export const WORKPLACES = ["any", "remote", "on_site"] as const;
export const CURRENCIES = ["EUR", "USD", "GBP", "CHF", "SEK", "NOK", "DKK", "PLN", "CZK", "CAD", "AUD"] as const;
export const PERIODS = ["year", "month", "hour"] as const;

export interface Pay {
	amount: number;
	currency: (typeof CURRENCIES)[number];
	per: (typeof PERIODS)[number];
}

export interface SavedSearch {
	id: string;
	/** The owner's name for it. Empty: it has none. */
	title: string;
	/** Empty: any kind of work. */
	kinds: string[];
	workplace: (typeof WORKPLACES)[number];
	/** Empty: anywhere in the world. */
	countries: string[];
	pay: Pay | null;
	/** Languages to work in, one of them is enough. Empty: any. */
	languages: string[];
	/** The employer has to sponsor a visa. */
	sponsor: boolean;
	note: string;
	enabled: boolean;
}

export const SEARCH_FIELDS = ["title", "kinds", "workplace", "countries", "pay", "languages", "sponsor", "note", "enabled"] as const;
const JSONS = ["kinds", "countries", "pay", "languages"] as const;

export const searchTarget: Target = {
	type: "search",
	table: "jobs_searches",
	fields: { ...Object.fromEntries(SEARCH_FIELDS.map((f) => [f, (JSONS as readonly string[]).includes(f) ? json(f) : plain(f)])), deleted },
	stamped: false,
};

/** What a visa asks for in 2027, offered when a search is about that country. */
export const PAY_HINTS: readonly { country: string; pay: Pay; about: string }[] = [
	{ country: "Germany", pay: { amount: 48_108.6, currency: "EUR", per: "year" }, about: "Starting minimum for 2027" },
	{ country: "Netherlands", pay: { amount: 4_523, currency: "EUR", per: "month" }, about: "Starting minimum for 2027 under 30, before holiday pay. The employer must be a sponsor recognised by the IND" },
];

// ---------- In words ----------

export const listed = (items: readonly string[]): string => (items.length < 2 ? items.join("") : `${items.slice(0, -1).join(", ")} or ${items.at(-1)}`);

const SIGNS: Partial<Record<Pay["currency"], string>> = { EUR: "€", USD: "$", GBP: "£" };
export function payText({ amount, currency, per }: Pay): string {
	const figure = amount.toLocaleString("en", { minimumFractionDigits: Number.isInteger(amount) ? 0 : 2, maximumFractionDigits: 2 });
	return `${SIGNS[currency] ?? `${currency} `}${figure} ${per === "hour" ? "an" : "a"} ${per}`;
}

const inCountry = (name: string) => (/^(United |Netherlands$|Philippines$)/.test(name) ? `the ${name}` : name);

/** A kind of work of its own: whatever the owner's profile qualifies them for. */
export const FITS_PROFILE = "Anything that fits my profile";

/** "Remote IT jobs anywhere in the world". The app says the same (SearchFormat.kt). */
export function searchSentence({ kinds, workplace, countries }: Pick<SavedSearch, "kinds" | "workplace" | "countries">): string {
	const how = { any: "", remote: "remote", on_site: "on-site" }[workplace];
	const named = kinds.filter((k) => k !== FITS_PROFILE);
	const fits = named.length < kinds.length && (named.length ? "and others that fit my profile" : "that fit my profile");
	const what = [kinds.length ? "" : "any", how, listed(named), "jobs", fits].filter(Boolean).join(" ");
	return `${what[0].toUpperCase()}${what.slice(1)} ${countries.length ? `in ${listed(countries.map(inCountry))}` : "anywhere in the world"}`;
}

/** What a search is called: as the owner said, or else by what it looks for. */
export const searchTitle = (s: Pick<SavedSearch, "title" | "kinds" | "workplace" | "countries">): string => s.title || searchSentence(s);

/** What a job has to have, each in a few words. */
export const mustHaves = (s: SavedSearch): string[] => [
	...(s.pay ? [`At least ${payText(s.pay)}`] : []),
	...(s.languages.length ? [`Work in ${listed(s.languages)}`] : []),
	...(s.sponsor ? ["The employer sponsors a visa"] : []),
];

// ---------- Reading and changing ----------

type Row = Record<string, unknown>;
const COLUMNS = `id, ${SEARCH_FIELDS.join(", ")}`;
const fromRow = (r: Row): SavedSearch =>
	({ ...r, ...Object.fromEntries(JSONS.map((f) => [f, JSON.parse(r[f] as string)])), sponsor: !!r.sponsor, enabled: !!r.enabled }) as unknown as SavedSearch;

export async function listSearches(env: AppEnv): Promise<SavedSearch[]> {
	return (await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_searches WHERE deleted_at IS NULL ORDER BY created_at, id`).all<Row>()).results.map(fromRow);
}

async function find(env: AppEnv, id: string): Promise<SavedSearch | null> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_searches WHERE id = ? AND deleted_at IS NULL`).bind(id).first<Row>();
	return row && fromRow(row);
}

export async function getSavedSearch(env: AppEnv, id: string): Promise<SavedSearch> {
	const s = await find(env, id);
	if (!s) throw new HttpError(404, "No such search");
	return s;
}

function payOf(v: unknown): Pay | null {
	if (v === null) return null;
	const p = object(v, "pay", ["amount", "currency", "per"]);
	return { amount: number(p.amount, "pay.amount", 1, 100_000_000), currency: oneOf(p.currency, "pay.currency", CURRENCIES), per: oneOf(p.per, "pay.per", PERIODS) };
}

const READ: { [F in (typeof SEARCH_FIELDS)[number]]: (v: unknown) => SavedSearch[F] } = {
	title: (v) => text(v, "title", 100).replace(/\s+/g, " "),
	kinds: (v) => texts(v, "kinds", 30, 100),
	workplace: (v) => oneOf(v, "workplace", WORKPLACES),
	countries: (v) => texts(v, "countries", 100, 100),
	pay: payOf,
	languages: (v) => texts(v, "languages", 20, 60),
	sponsor: (v) => yesNo(v, "sponsor"),
	note: (v) => text(v, "note", 2000),
	enabled: (v) => yesNo(v, "enabled"),
};
const read = (body: Fields): Partial<SavedSearch> => Object.fromEntries(SEARCH_FIELDS.filter((f) => body[f] !== undefined).map((f) => [f, READ[f](body[f])]));

export function addSearch(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: SavedSearch; created: boolean }> {
	const id = requestedId(caller, body.id);
	const fields = { title: "", kinds: [], workplace: "any" as const, countries: [], pay: null, languages: [], sponsor: false, note: "", enabled: true, ...read(body) };
	return once(
		() => usedId(env, "jobs_searches", id, () => find(env, id)),
		async () => {
			const stored = { ...fields, ...Object.fromEntries(JSONS.map((f) => [f, JSON.stringify(fields[f])])), sponsor: Number(fields.sponsor), enabled: Number(fields.enabled) };
			await add(env, caller, searchTarget, id, insert(env, "jobs_searches", { id, ...stored, created_at: now() }), fields, { summary: `Added the search ${searchTitle(fields)}`, runId });
			return { id, ...fields };
		},
	);
}

export async function updateSearch(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<SavedSearch> {
	const from = await getSavedSearch(env, id);
	const to = read(body);
	const switched = Object.keys(to).join() === "enabled";
	await edit(env, caller, searchTarget, id, { ...from }, to, { summary: `${switched ? `Switched ${to.enabled ? "on" : "off"}` : "Changed"} the search ${searchTitle({ ...from, ...to })}`, runId });
	return getSavedSearch(env, id);
}

export async function deleteSearch(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	const { id: _, ...fields } = await getSavedSearch(env, id);
	await remove(env, caller, searchTarget, id, fields, { summary: `Deleted the search ${searchTitle(fields)}`, runId });
}
