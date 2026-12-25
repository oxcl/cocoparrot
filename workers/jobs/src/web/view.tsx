// What every page shares: who looks at it, and the frame of Coco Jobs around it.
import type { Identity } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { formHandler, show as showPage, webUi, type Done, type Frame, type Note, type Page, type Typed } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import type { Child } from "hono/jsx";
import type { Owner } from "../caller";
import type { AppEnv } from "../lib";

export type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity; owner: Owner; typed?: Typed } };
export type Web = Hono<WebEnv>;
export type Ctx = Context<WebEnv>;

export const ui = webUi({ name: "Coco Jobs", accent: ACCENTS.blue, mark: "briefcase", favicon: "/favicon.png", icon: "/icon.png" });

async function frameOf(c: Ctx, owner: Owner): Promise<Frame> {
	const waiting = await c.env.DB.prepare("SELECT COUNT(*) FROM items WHERE state = 'open' AND section = 'todo'").first<number>("COUNT(*)");
	return {
		sections: [
			{ id: "today", label: "Today", href: "/", icon: "today", count: waiting! },
			{ id: "jobs", label: "Jobs", href: "/jobs", icon: "briefcase" },
			{ id: "profile", label: "Profile", href: "/profile", icon: "user" },
			{
				id: "control",
				label: "Control",
				href: "/control",
				icon: "sliders",
				parts: [
					{ id: "activity", label: "Activity", href: "/control/activity", icon: "clock" },
					{ id: "search", label: "Search", href: "/control/search", icon: "target" },
					{ id: "agents", label: "Agents", href: "/control/agents", icon: "robot" },
					{ id: "guide", label: "Guide", href: "/control/guide", icon: "book" },
					{ id: "settings", label: "Settings", href: "/control/settings", icon: "settings" },
				],
			},
		],
		main: { href: "/jobs/new", label: "Add a job", icon: "plus" },
		search: { action: "/jobs", label: "Search jobs" },
		account: { name: owner.username, links: [{ href: "/control/settings", label: "Settings", icon: "settings" }], logout: "/logout" },
	};
}

/** Answers a page. Only the owner has got the frame around it. */
export async function show(c: Ctx, page: Page, content: Child): Promise<Response> {
	const owner = c.get("owner");
	return showPage(c, ui, page, content, owner && (await frameOf(c, owner)));
}

/** The button of a note that takes back what was just done, by the ids of its activity, oldest first. `redo`: it was an undo itself. */
export const undoButton = (ids: readonly number[], redo = false): Note["button"] => (ids.length ? { label: redo ? "Redo" : "Undo", action: "/undo", fields: { ids: ids.join(",") } } : undefined);

/** A form's destination: it makes the change through the same code as the API, and the next page offers to undo it. */
export const onPost = (web: Web, path: string, change: (c: Ctx, form: FormData) => Promise<Omit<Done, "button">>, page?: (c: Ctx) => Promise<Response>): void => {
	web.post(
		path,
		formHandler(async (c: Ctx, form) => ({ ...(await change(c, form)), button: undoButton(c.var.owner.changes) }), page),
	);
};
