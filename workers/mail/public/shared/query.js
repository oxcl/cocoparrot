// Generated from packages/items/src/query.ts (packages/web-ui/test/mail-shared.test.ts). Don't edit.
import { isoDay } from "./dates.js";
import { normalize } from "./fold.js";

/**
 * The Coco query syntax, shared by every app and server (docs/SHARED.md §2; `fixtures/query.json` is the contract, the
 * Kotlin twin is `core:items` CocoQuery.kt).
 */
                            
	                                                                        
	                
	               
	             
	                                                                 
	               
	                                                                                    
	             
	                  
	                
	                                                                                                          
	              
	                  
	                                                                                                                    
	                     
	                                                                                               
	                      
	                                                                    
	                                
 

                               
	   
	                                                                                                                  
	                                                                                                                
	                                                     
	   
	               
 

const MAX_TERMS = 8;
// Java's \s and \S (Kotlin's Regex) are ASCII-only; keep the same token boundaries as the phone.
const TOKEN = /([A-Za-z]+):"([^"]*)"|([A-Za-z]+):([^ \t\n\x0B\f\r]*)|"([^"]*)"|([^ \t\n\x0B\f\r]+)/g;
const PHONEISH = /^[+\d\-().]+$/;
const SPACES = /[ \t\n\x0B\f\r]+/g;

export function isEmptyQuery(q           )          {
	return (
		!q.terms.length && !q.from.length && !q.to.length && !q.with.length && !q.in.length &&
		!q.unread && !q.sent && !q.received && !q.after && !q.before && !Object.keys(q.extra).length
	);
}

export function parse(raw        , extraKeys                    = [], options               = {})            {
	const folding = options.fold ?? true;
	const fold = (s        ) => (folding ? normalize(s) : s).trim().replace(SPACES, " ");
	const term = (t        )                => {
		if (!t) return null;
		if (!folding || !PHONEISH.test(t) || !/\d/.test(t)) return t;
		const digits = t.replace(/\D/g, "");
		return digits.length > 10 ? digits.slice(-10) : digits;
	};
	const q            = { terms: [], from: [], to: [], with: [], in: [], unread: false, sent: false, received: false, after: null, before: null, extra: {} };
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
export function formatQuery(q           )         {
	const clean = (v        ) => v.replaceAll('"', " ").replace(SPACES, " ").trim();
	const pair = (key        , value        )         => {
		const v = clean(value);
		return !v ? "" : /[ \t\n\x0B\f\r]/.test(v) ? `${key}:"${v}"` : `${key}:${v}`;
	};
	return [
		...q.terms.map((t) => {
			const v = clean(t);
			// Quoted when it would otherwise be split or read as a filter; bare words keep the phone-number folding.
			return !v ? "" : /[ \t\n\x0B\f\r:]/.test(v) ? `"${v}"` : v;
		}),
		...(["from", "to", "with", "in"]         ).flatMap((k) => q[k].map((v) => pair(k, v))),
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
