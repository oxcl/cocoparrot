// What every page shares: who looks at it, and the frame of Coco Pills around it.
import type { Identity } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { formHandler, show as showPage, webUi, type Done, type Frame, type Page, type Typed } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import type { Child } from "hono/jsx";
import type { AppEnv } from "../lib";

export type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity; typed?: Typed } };
export type Web = Hono<WebEnv>;
export type Ctx = Context<WebEnv>;

export const ui = webUi({ name: "Coco Pills", accent: ACCENTS.green, mark: "pill", favicon: "/favicon.png", icon: "/icon.png" });

/** The signed-in user. Every page but signing in has one (index.tsx). */
export const uid = (c: Ctx) => c.get("identity").userId;

const frameOf = (c: Ctx): Frame => ({
	sections: [
		{ id: "today", label: "Today", href: "/", icon: "today" },
		{ id: "pills", label: "Pills", href: "/pills", icon: "pill" },
		{ id: "history", label: "History", href: "/history", icon: "clock" },
		{ id: "settings", label: "Settings", href: "/settings", icon: "settings" },
	],
	main: { href: "/pills/new", label: "New pill", icon: "plus" },
	search: { action: "/pills", label: "Search pills" },
	account: { name: c.get("identity").username, links: [{ href: c.env.AUTH_CONSOLE_URL, label: "Coco account", icon: "user" }], logout: "/logout" },
});

export const show = (c: Ctx, page: Page, content: Child): Promise<Response> => showPage(c, ui, page, content, c.get("identity") && frameOf(c));

/** A form's destination. `page` is the page of the form, answered again when it is refused. */
export const onPost = (web: Web, path: string, change: (c: Ctx, form: FormData) => Promise<Done>, page?: (c: Ctx) => Promise<Response>): void => {
	web.post(path, formHandler(change, page));
};
