// What every page shares: who looks at it, and the frame of Coco Dialer around it.
import type { Identity } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { formHandler, show as showPage, webUi, type Done, type Frame, type Page, type Typed } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import type { Child } from "hono/jsx";
import { APP_NAME, type AppEnv } from "../lib";

export type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity; typed?: Typed } };
export type Web = Hono<WebEnv>;
export type Ctx = Context<WebEnv>;

export const ui = webUi({ name: APP_NAME, accent: ACCENTS.green, mark: "call", favicon: "/favicon.png", icon: "/icon.png" });

export const uid = (c: Ctx): number => c.get("identity").userId;

const frameOf = (c: Ctx): Frame => ({
	sections: [
		{ id: "home", label: "Contacts", href: "/", icon: "users" },
		{ id: "settings", label: "Settings", href: "/settings", icon: "settings" },
	],
	main: { href: "/contacts/new", label: "Add contact", icon: "plus" },
	search: { action: "/", label: "Search contacts" },
	account: { name: c.get("identity").username, links: [{ href: "/settings", label: "Settings", icon: "settings" }], logout: "/logout" },
});

/** Answers a page, with the frame around it for someone who is signed in. */
export const show = (c: Ctx, page: Page, content: Child): Promise<Response> => showPage(c, ui, page, content, c.get("identity") && frameOf(c));

/** A form's destination. `page` is the page the form is on, which a refused one is shown on again. */
export const onPost = (web: Web, path: string, change: (c: Ctx, form: FormData) => Promise<Done>, page?: (c: Ctx) => Promise<Response>): void => {
	web.post(path, formHandler(change, page));
};
