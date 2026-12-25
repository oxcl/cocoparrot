// What a page needs to know about the request, and what the last change left to say. A form is a POST that changes
// something and redirects; one that is refused answers its own page with the error and everything that was typed.
import { HttpError } from "@coco/worker-kit";
import type { Context } from "hono";
import { deleteCookie, getCookie, setCookie } from "hono/cookie";
import { createContext } from "hono/jsx";
import type { ContentfulStatusCode } from "hono/utils/http-status";

/** A form that was sent and refused. */
export interface Typed {
	/** The path it was sent to, which is what tells forms apart. */
	action: string;
	values: FormData;
	error: string;
	status: ContentfulStatusCode;
	/** The form is on the page. If it isn't any more, the page shows the texts, so that they aren't lost. */
	placed: boolean;
}

/** The app's own context, whatever else is in it; `typed` is where a refused form waits for its page. */
export type AnyCtx = Context<any>;
export const typedOf = (c: AnyCtx): Typed | undefined => c.get("typed");

export interface ViewState {
	/** The time zone of whoever looks at the page. */
	zone: string;
	/** Where the page is, for its forms to come back to. */
	path: string;
	typed?: Typed;
}
export const View = createContext<ViewState>({ zone: "UTC", path: "/" });

export function isZone(zone: string): boolean {
	try {
		new Intl.DateTimeFormat("en", { timeZone: zone });
		return true;
	} catch {
		return false;
	}
}

/** The time zone the browser said it is in (coco.client.js), else where Cloudflare thinks it is. */
export function zoneOf(c: AnyCtx): string {
	const zones = [getCookie(c, "zone"), (c.req.raw as { cf?: { timezone?: string } }).cf?.timezone];
	return zones.find((z) => z && isZone(z)) ?? "UTC";
}

/** The page the browser is on, for coming back to it. */
export const pathOf = (c: AnyCtx): string => {
	const { pathname, search } = new URL(c.req.url);
	return pathname + search;
};

/** A path of this app that a form named to go back to, never another site. */
export const backTo = (path: unknown, otherwise: string): string => (typeof path === "string" && /^\/(?![/\\])[^\\\s]*$/.test(path) ? path : otherwise);

// ---------- What a change says on the next page ----------

export interface Note {
	text: string;
	error?: true;
	/** One thing to do about it, like taking it back: a form that is only a button. */
	button?: { label: string; action: string; fields: Record<string, string> };
	/** The form that was saved: its text needs no keeping any more. */
	saved?: string;
}

/** A cookie for one page view, so that nobody can make a link that says something in the app's name. */
const NOTE = "note";
const NOTE_FLAGS = { httpOnly: true, secure: true, sameSite: "Lax", path: "/" } as const;

export const leaveNote = (c: AnyCtx, note: Note) => setCookie(c, NOTE, JSON.stringify({ ...note, text: note.text.slice(0, 500) }), { ...NOTE_FLAGS, maxAge: 60 });

export function takeNote(c: AnyCtx): Note | null {
	const left = getCookie(c, NOTE);
	if (!left) return null;
	deleteCookie(c, NOTE, NOTE_FLAGS);
	try {
		return JSON.parse(left);
	} catch {
		return null;
	}
}

// ---------- Reading and answering forms ----------

export async function readForm(c: AnyCtx): Promise<FormData> {
	try {
		return await c.req.raw.formData();
	} catch {
		throw new HttpError(400, "This isn't a form the browser could have sent");
	}
}

/** A field as text. Browsers send line ends as CR LF; everything here is stored and compared with LF. */
export const textOf = (form: FormData, name: string): string => {
	const v = form.get(name);
	return typeof v === "string" ? v.replace(/\r\n?/g, "\n") : "";
};
/** A field of one line, however it was typed or pasted. */
export const lineOf = (form: FormData, name: string): string => textOf(form, name).replace(/\s+/g, " ").trim();
export const textsOf = (form: FormData, name: string): string[] => form.getAll(name).filter((v) => typeof v === "string");

/** What was typed as an address: "example.org" means https. */
export const addressOf = (typed: string): string => {
	const s = typed.trim();
	return !s || /^[a-z][a-z0-9+.-]*:/i.test(s) ? s : `https://${s}`;
};

/** The links of `LinkFields`. */
export function linksOf(form: FormData, address = addressOf): { label: string; url: string; kind?: string }[] {
	const [labels, kinds] = [textsOf(form, "linkLabel"), textsOf(form, "linkKind")];
	return textsOf(form, "linkUrl").flatMap((url, i) => (url.trim() ? [{ label: labels[i] ?? "", url: address(url), ...(kinds[i] && { kind: kinds[i] }) }] : []));
}

/** Messages may start with the name of a field in the API: "startYear" is "Start year" on a page, "url" a "Link". */
export function errorText(message: string): string {
	const words = message.replace(/^url\b/, "link").replace(/^[a-z]+([A-Z][a-z]+)+/, (name) => name.replace(/[A-Z]/g, (l) => ` ${l.toLowerCase()}`));
	return words.charAt(0).toUpperCase() + words.slice(1);
}

export interface Done {
	/** Where to go on. */
	to: string;
	/** What was done, for that page to say, and what can be done about it. */
	says: string;
	button?: Note["button"];
}

/** Thrown by a change that isn't one yet, like "one more row": the form is shown again with these values and no error. */
export class ShowAgain extends Error {
	constructor(readonly values: FormData) {
		super("The form is shown again");
	}
}

/** The script of a page sent this (coco.client.js): it stays where it is and wants to know how it went, not a page. */
export const inBackground = (c: AnyCtx): boolean => c.req.header("accept") === "application/json";

/**
 * The answer to a form. `change` makes the change and says where to go on. If it is refused (an HttpError), `page` answers
 * the page of the form again, with the error and what was typed on it; without `page` the browser goes back to where the
 * button was.
 */
export const formHandler =
	<C extends AnyCtx>(change: (c: C, form: FormData) => Promise<Done>, page?: (c: C) => Promise<Response>) =>
	async (c: C): Promise<Response> => {
		const values = await readForm(c);
		try {
			const { to, says, button } = await change(c, values);
			if (inBackground(c)) return c.body(null, 204);
			leaveNote(c, { text: says, button, saved: c.req.path });
			return c.redirect(to, 303);
		} catch (err) {
			if (err instanceof ShowAgain && page) {
				c.set("typed", { action: c.req.path, values: err.values, error: "", status: 200, placed: false } satisfies Typed);
				return page(c);
			}
			if (!(err instanceof HttpError)) throw err;
			const error = errorText(err.message);
			if (inBackground(c)) return c.json({ error }, err.status);
			if (!page) {
				leaveNote(c, { text: error, error: true });
				return c.redirect(backTo(values.get("back"), "/"), 303);
			}
			c.set("typed", { action: c.req.path, values, error, status: err.status, placed: false } satisfies Typed);
			return page(c);
		}
	};
