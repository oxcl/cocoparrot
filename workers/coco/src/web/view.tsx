// What every page of Coco Cloud shares: who looks at it, and the frame around it.
import type { AuthBinding, Identity } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { formHandler, show as showPage, webUi, type Done, type Frame, type Page, type Typed } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import type { Child } from "hono/jsx";
import type { CocoEnv } from "../env";

export type CloudEnv = { Bindings: CocoEnv & { AUTH: AuthBinding }; Variables: { identity: Identity; typed?: Typed } };
export type Web = Hono<CloudEnv>;
export type Ctx = Context<CloudEnv>;

export const APP = "cloud";
export const ui = webUi({ name: "Coco Cloud", accent: ACCENTS.green, mark: "cloud", favicon: "/favicon.png", icon: "/icon.png" });

const frameOf = (c: Ctx): Frame => ({
	sections: [
		{ id: "apps", label: "Apps", href: "/", icon: "agenda" },
		{ id: "ai", label: "AI", href: "/ai", icon: "sparkle" },
		{ id: "server", label: "Server", href: "/server", icon: "cloud" },
	],
	account: { name: c.get("identity").username, links: [{ href: "/server", label: "Server", icon: "cloud" }], logout: "/logout" },
});

/** Answers a page, with the frame around it for someone who is signed in. */
export const show = (c: Ctx, page: Page, content: Child): Promise<Response> => showPage(c, ui, page, content, c.get("identity") && frameOf(c));

/** A form's destination. `page` is the page the form is on, which a refused one is shown on again. */
export const onPost = (web: Web, path: string, change: (c: Ctx, form: FormData) => Promise<Done>, page?: (c: Ctx) => Promise<Response>): void => {
	web.post(path, formHandler(change, page));
};
