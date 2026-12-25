// What every page shares: who looks at it, and the frame of Coco Birthday around it.
import type { Identity } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { formHandler, show as showPage, webUi, type Done, type Frame, type Page, type Typed } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import type { Child } from "hono/jsx";
import type { AppEnv } from "../lib";
import type { People } from "./people-data";

export type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity; people?: People; typed?: Typed } };
export type Web = Hono<WebEnv>;
export type Ctx = Context<WebEnv>;

export const ui = webUi({ name: "Coco Birthday", accent: ACCENTS.blue, mark: "cake", favicon: "/favicon.png", icon: "/icon.png" });

export const uid = (c: Ctx): number => c.get("identity").userId;

function frameOf(c: Ctx, section?: string): Frame {
	const starred = section === "starred";
	return {
		sections: [
			// The number is of people to congratulate now.
			{ id: "home", label: "Upcoming", href: "/", icon: "calendar", count: c.get("people")?.all.filter((p) => p.events[0].daysAway === 0).length },
			{ id: "starred", label: "Starred", href: "/starred", icon: "star" },
			{ id: "settings", label: "Settings", href: "/settings", icon: "settings" },
		],
		main: { href: starred ? "/people/new?list=starred" : "/people/new", label: "Add person", icon: "plus" },
		search: starred ? { action: "/starred", label: "Search starred people" } : { action: "/", label: "Search people" },
		account: { name: c.get("identity").username, links: [{ href: "/settings", label: "Settings", icon: "settings" }], logout: "/logout" },
	};
}

/** Answers a page, with the frame around it for someone who is signed in. */
export const show = (c: Ctx, page: Page, content: Child): Promise<Response> => showPage(c, ui, page, content, c.get("identity") && frameOf(c, page.section));

/** A form's destination. `page` is the page the form is on, which a refused one is shown on again. */
export const onPost = (web: Web, path: string, change: (c: Ctx, form: FormData) => Promise<Done>, page?: (c: Ctx) => Promise<Response>): void => {
	web.post(path, formHandler(change, page));
};
