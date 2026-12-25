import { isoDay } from "./dates";
import { normalize } from "./fold";

/**
 * The Coco query syntax, shared by every app and server (docs/SHARED.md §2; `fixtures/query.json` is the contract, the
 * Kotlin twin is `core:items` CocoQuery.kt).
 */
export interface CocoQuery {
	/** Free words and "quoted phrases"; every one must match. At most 8. */
	terms: string[];
	from: string[];
	to: string[];
	/** `with:` the other party, whichever direction (from or to). */
	with: string[];
	/** Container names (mail: account email, sms: line name), matched as substrings. */
	in: string[];
	/** `is:unread` */
	unread: boolean;
	/** `is:sent` / `is:received`: written by the person / by the other party. Both together match nothing. */
	sent: boolean;
	received: boolean;
	/** `after:YYYY-MM-DD`: from the start of that day, in the person's time zone (`dateRange`). The latest one wins. */
	after: string | null;
	/** `before:YYYY-MM-DD`: up to, not including, the start of that day. The earliest one wins. */
	before: string | null;
	/** `key:value` pairs for the keys the app passed in `extraKeys`. */
	extra: Record<string, string[]>;
}

export interface ParseOptions {
	/**
	 * Fold values with `normalize` and reduce phone-number-looking terms to their digits (default). `false` keeps the
	 * words as typed (only whitespace collapsed): for handing a query to a provider's own search, which has its own
	 * matching rules and should see the user's spelling.
	 */
	fold?: boolean;
}

const MAX_TERMS = 8;
// Java's \s and \S (Kotlin's Regex) are ASCII-only; keep the same token boundaries as the phone.
const TOKEN = /([A-Za-z]+):"([^"]*)"|([A-Za-z]+):([^ \t\n\x0B\f\r]*)|"([^"]*)"|([^ \t\n\x0B\f\r]+)/g;
const PHONEISH = /^[+\d\-().]+$/;
const SPACES = /[ \t\n\x0B\f\r]+/g;

export function isEmptyQuery(q: CocoQuery): boolean {
	return (
		!q.terms.length && !q.from.length && !q.to.length && !q.with.length && !q.in.length &&
		!q.unread && !q.sent && !q.received && !q.after && !q.before && !Object.keys(q.extra).length
	);
}

export function parse(raw: string, extraKeys: readonly string[] = [], options: ParseOptions = {}): CocoQuery {
	const folding = options.fold ?? true;
	const fold = (s: string) => (folding ? normalize(s) : s).trim().replace(SPACES, " ");
	const term = (t: string): string | null => {
		if (!t) return null;
		if (!folding || !PHONEISH.test(t) || !/\d/.test(t)) return t;
		const digits = t.replace(/\D/g, "");
		return digits.length > 10 ? digits.slice(-10) : digits;
	};
	const q: CocoQuery = { terms: [], from: [], to: [], with: [], in: [], unread: false, sent: false, received: false, after: null, before: null, extra: {} };
	const extras = new Set(extraKeys.map((k) => k.toLowerCase()));
	for (const m of raw.matchAll(TOKEN)) {
		const [whole, k1 = "", v1 = "", k2 = "", v2 = "", quoted = ""] = m;
		const key = (k1 || k2).toLowerCase();
		const value = fold(k1 ? v1 : v2);
		if (key && value) {
			if (key === "from" || key === "to" || key === "with" || key === "in") {
				q[key].push(value);
				continue;
			}
			const flag = key === "is" ? value.toLowerCase() : "";
			if (flag === "unread" || flag === "sent" || flag === "received") {
				q[flag] = true;
				continue;
			}
			// A date that doesn't exist stays an ordinary word, like other unknown key:value pairs.
			const day = key === "after" || key === "before" ? isoDay(value) : null;
			if (day) {
				if (key === "after") q.after = q.after && q.after > day ? q.after : day;
				else q.before = q.before && q.before < day ? q.before : day;
				continue;
			}
			if (extras.has(key)) {
				(q.extra[key] ??= []).push(value);
				continue;
			}
		}
		if (quoted || (whole.startsWith('"') && whole.endsWith('"'))) {
			const phrase = fold(quoted);
			if (phrase) q.terms.push(phrase);
		} else {
			const t = term(fold(whole));
			if (t) q.terms.push(t);
		}
	}
	q.terms = q.terms.slice(0, MAX_TERMS);
	return q;
}

/**
 * A query written back in the syntax `parse` reads, for code that builds searches (the agentic search) and hands them to
 * the same adapters as typed ones. Quotes inside a value are dropped (the syntax has no escape).
 */
export function formatQuery(q: CocoQuery): string {
	const clean = (v: string) => v.replaceAll('"', " ").replace(SPACES, " ").trim();
	const pair = (key: string, value: string): string => {
		const v = clean(value);
		return !v ? "" : /[ \t\n\x0B\f\r]/.test(v) ? `${key}:"${v}"` : `${key}:${v}`;
	};
	return [
		...q.terms.map((t) => {
			const v = clean(t);
			// Quoted when it would otherwise be split or read as a filter; bare words keep the phone-number folding.
			return !v ? "" : /[ \t\n\x0B\f\r:]/.test(v) ? `"${v}"` : v;
		}),
		...(["from", "to", "with", "in"] as const).flatMap((k) => q[k].map((v) => pair(k, v))),
		q.unread ? "is:unread" : "",
		q.sent ? "is:sent" : "",
		q.received ? "is:received" : "",
		q.after ? `after:${q.after}` : "",
		q.before ? `before:${q.before}` : "",
		...Object.entries(q.extra).flatMap(([k, values]) => values.map((v) => pair(k, v))),
	]
		.filter(Boolean)
		.join(" ");
}
