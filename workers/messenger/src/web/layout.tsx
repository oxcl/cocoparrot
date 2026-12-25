import type { Identity } from "@coco/auth-sdk";
import { AppShell, Icon, Page, type IconName, type NavItem, type Search } from "@coco/web-ui";
import type { Context, MiddlewareHandler } from "hono";
import type { Child } from "hono/jsx";
import { principalFor, type Principal } from "../auth";
import { views, type View } from "../core";
import type { AppEnv } from "../lib";

export type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity; p: Principal } };

export const NAME = "Coco Messenger";
export const ICON = "/favicon.png";
export const MARK: IconName = "chat";

export const signedIn = (c: Context<WebEnv>) => c.get("identity") as Identity | undefined;

/** The clocks of the machines that read a page and that number changes (@coco/live) differ by less than this. */
const CLOCKS_MS = 250;

export const requireLogin: MiddlewareHandler<WebEnv> = async (c, next) => {
	const identity = signedIn(c);
	if (!identity) return c.redirect("/login");
	c.set("p", await principalFor(c.env, c.executionCtx, identity));
	await next();
};

/** Icons of the views (their `icon` names, docs/messenger/API.md). */
const VIEW_ICONS: Record<string, IconName> = {
	inbox: "inbox",
	unread: "unread",
	star: "star",
	all: "chat",
	archive: "archive",
	sent: "send",
	drafts: "draft",
	spam: "spam",
	trash: "trash",
};

export type Views = Awaited<ReturnType<typeof views>>["groups"];

/** A signed-in page. `active` is the open view's id, or "settings". */
export function AppPage(props: {
	c: Context<WebEnv>;
	title: string;
	groups: Views;
	active: string;
	search?: Search;
	dialog?: Child;
	children: Child;
}) {
	const { c, active } = props;
	const item = (v: View): NavItem => ({
		href: `/v/${encodeURIComponent(v.id)}`,
		label: v.name,
		active: v.id === active,
		count: v.unread ?? v.count,
		...(v.line
			? { dot: { name: v.name, hollow: !v.line.online }, sub: `${v.line.deviceName}${v.line.online ? "" : " · offline"}` }
			: { icon: VIEW_ICONS[v.icon] ?? "chat" }),
	});
	return (
		<Page title={props.title} app={NAME} icon={ICON} live={{ path: "/api/v1/live", since: c.var.p.at - CLOCKS_MS }}>
			<AppShell
				app={NAME}
				mark={MARK}
				action={{ href: "/compose", label: "New message", icon: "edit" }}
				nav={[
					...props.groups.map((g) => ({ title: g.name, items: g.views.map(item), empty: g.id === "lines" ? "No phones paired" : undefined })),
					{ items: [{ href: "/settings", label: "Settings", icon: "settings", active: active === "settings" }] },
				]}
				search={props.search ?? { action: "/v/all", placeholder: "Search messages" }}
				account={{
					name: c.var.p.user.username,
					menu: (
						<>
							<p>
								Signed in as <b>{c.var.p.user.username}</b>
							</p>
							<a class="nav-item" href={c.env.AUTH_CONSOLE_URL}>
								<Icon name="user" />
								<span>Coco account</span>
							</a>
							<form method="post" action="/logout">
								<button class="nav-item">
									<Icon name="signout" />
									<span>Sign out</span>
								</button>
							</form>
						</>
					),
				}}
				dialog={props.dialog}
			>
				{props.children}
			</AppShell>
		</Page>
	);
}
