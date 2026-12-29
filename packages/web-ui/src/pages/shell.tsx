// The frame around every page: where the app's sections are, who is signed in, and what the last change says.
import { raw } from "hono/html";
import type { Child } from "hono/jsx";
import type { WebUi } from "./assets";
import { LostText, Problem, SearchBox, type SearchProps } from "./form";
import { Icon, type IconName } from "./icons";
import { Avatar, Button, Menu, MenuLink, PageHead, type HeadProps, type Way } from "./pieces";
import { pathOf, takeNote, typedOf, View, zoneOf, type AnyCtx, type Note } from "./request";

/** The page around the page. */
export const Document = ({ ui, title, children }: { ui: WebUi; title: string; children: Child }) => (
	<>
		{raw("<!DOCTYPE html>")}
		<html lang="en">
			<head>
				<meta charset="utf-8" />
				<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
				<meta name="color-scheme" content="light dark" />
				<title>{title === ui.name ? title : `${title} · ${ui.name}`}</title>
				<link rel="icon" href={ui.favicon} />
				<link rel="apple-touch-icon" href={ui.icon} />
				<link rel="stylesheet" href={ui.href("coco.css")} />
				<script src={ui.href("coco.js")} defer></script>
			</head>
			{children}
		</html>
	</>
);

const Brand = ({ ui }: { ui: WebUi }) => (
	<a class="brand" href="/">
		<Icon name={ui.mark} size={26} />
		<b>{ui.name}</b>
	</a>
);

/** Nothing here yet: what will be, and how to begin. */
export const Empty = ({ children, action }: { children: Child; action?: Child }) => (
	<div class="empty">
		<p>{children}</p>
		{action}
	</div>
);

/** What the last change did, until the next page. The X loads this page again, where the note is gone; with scripts it only takes it away. */
const Toast = ({ note, path }: { note: Note; path: string }) => (
	<div class={note.error ? "toast error" : "toast"} role="status" data-saved={note.saved}>
		<span class="sign">
			<Icon name={note.error ? "alert" : "check"} size={16} />
		</span>
		<span class="says">{note.text}</span>
		{note.button && (
			<form method="post" action={note.button.action}>
				{Object.entries({ ...note.button.fields, back: path }).map(([name, value]) => (
					<input type="hidden" name={name} value={value} />
				))}
				<button class="link">{note.button.label}</button>
			</form>
		)}
		<a href={path} data-dismiss aria-label="Close this message">
			<Icon name="close" size={18} />
		</a>
	</div>
);

// ---------- The frame ----------

export interface Place extends Way {
	id: string;
	icon: IconName;
	/** How many things wait there. */
	count?: number;
	/** What is in it. The sidebar shows these below its name; the tabs of a phone show only the section, whose page leads to them. */
	parts?: readonly { id: string; href: string; label: string; icon: IconName }[];
}

/** What is around every page of someone who is signed in. */
export interface Frame {
	sections: readonly Place[];
	/** The one thing to do from anywhere: on top of the sidebar, and a round button on the phone's pages that say so (`main`). */
	main?: Way & { icon: IconName };
	search?: SearchProps;
	account: { name: string; links: readonly (Way & { icon: IconName })[]; logout: string };
}

export interface Page {
	title: string;
	/** Where this page is, for the forms on it to come back to. */
	path: string;
	/** The section and the part of it this page is in. */
	section?: string;
	part?: string;
	/** What the search box holds. A page that has it is about searching: phones show the box too. */
	search?: Partial<SearchProps>;
	/** Phones show the button of `Frame.main`. */
	main?: boolean;
	/** What goes with the title. `false`: the content brings its own heading. */
	head?: false | HeadProps;
	/** The content reaches to the edges of the window, like a {@link Split}. */
	full?: boolean;
}

function Sidebar({ ui, frame, page }: { ui: WebUi; frame: Frame; page: Page }) {
	const single = frame.sections.filter((s) => !s.parts);
	const groups = frame.sections.filter((s) => s.parts);
	return (
		<div class="sidebar">
			<nav aria-label="Sections">
				<Brand ui={ui} />
				{frame.main && (
					<Button kind="primary" href={frame.main.href} icon={frame.main.icon}>
						{frame.main.label}
					</Button>
				)}
				{single.map((s) => (
					<a class="place" href={s.href} aria-current={s.id === page.section ? "page" : undefined}>
						<Icon name={s.icon} />
						<span>{s.label}</span>
						{!!s.count && <span class="count">{s.count}</span>}
					</a>
				))}
				{groups.map((s) => (
					<>
						<a class="group-name" href={s.href} aria-current={s.id === page.section && !page.part ? "page" : undefined}>
							{s.label}
						</a>
						{s.parts!.map((p) => (
							<a class="place" href={p.href} aria-current={s.id === page.section && p.id === page.part ? "page" : undefined}>
								<Icon name={p.icon} />
								<span>{p.label}</span>
							</a>
						))}
					</>
				))}
			</nav>
		</div>
	);
}

const Account = ({ account }: { account: Frame["account"] }) => (
	<Menu label={`Account of ${account.name}`} face={<Avatar name={account.name} />} end>
		<p class="who">
			Signed in as <b>{account.name}</b>
		</p>
		{account.links.map((l) => (
			<MenuLink href={l.href} icon={l.icon}>
				{l.label}
			</MenuLink>
		))}
		<LogoutForm action={account.logout} menu />
	</Menu>
);

/** Logging out asks first when there is text the browser keeps that isn't saved. */
export const LogoutForm = ({ action, menu }: { action: string; menu?: boolean }) => (
	<form method="post" action={action} data-logout>
		<button class={menu ? "menu-item" : "button"}>
			<Icon name="signout" size={18} />
			<span>Log out</span>
		</button>
	</form>
);

/** Answers a page. After a refused form it is that form's page again, with the error and the status that go with it. `frame` is left out for someone who isn't signed in. */
export async function show(c: AnyCtx, ui: WebUi, page: Page, content: Child, frame?: Frame): Promise<Response> {
	const typed = typedOf(c);
	// A page answered to a form isn't at the address of the request.
	const path = c.req.method === "GET" ? pathOf(c) : page.path;
	const view = { zone: zoneOf(c), path, typed };
	// First the content, which finds out whether the refused form is still on it.
	const inner = await (<View.Provider value={view}>{content}</View.Provider>).toString();
	const note = typed ? null : takeNote(c);
	const body = (
		<main id="main">
			{page.head !== false && <PageHead title={page.title} {...page.head} />}
			{/* A refused form that is on the page says itself what is wrong. */}
			{typed && !typed.placed && <Problem>{typed.error}</Problem>}
			<LostText />
			{raw(inner)}
		</main>
	);
	return c.html(
		<Document ui={ui} title={page.title}>
			<View.Provider value={view}>
				{frame ? (
					<body class={page.full ? "app full" : "app"}>
						<a class="skip" href="#main">
							Skip to the page
						</a>
						<div class="window">
							<Sidebar ui={ui} frame={frame} page={page} />
							<div class="stage">
								<header class={page.search ? "top searching" : "top"}>
									<Brand ui={ui} />
									{frame.search && (
										<>
											<SearchBox {...frame.search} {...page.search} />
											<a class="find" href={frame.search.action} aria-label={frame.search.label}>
												<Icon name="search" size={22} />
											</a>
										</>
									)}
									<Account account={frame.account} />
								</header>
								{note && <Toast note={note} path={path} />}
								{body}
							</div>
						</div>
						{page.main && frame.main && (
							<a class="fab" href={frame.main.href} aria-label={frame.main.label}>
								<Icon name={frame.main.icon} size={26} />
							</a>
						)}
						<nav class="tabs" aria-label="Sections">
							{frame.sections.map((s) => (
								<a href={s.href} aria-current={s.id === page.section ? "page" : undefined}>
									<span class="spot">
										<Icon name={s.icon} size={22} />
										{!!s.count && <span class="count">{s.count}</span>}
									</span>
									{s.label}
								</a>
							))}
						</nav>
					</body>
				) : (
					<body class="outside">
						<Brand ui={ui} />
						{body}
					</body>
				)}
			</View.Provider>
		</Document>,
		typed?.status ?? 200,
	);
}

/** Signing in, or the second step of it: one small card. */
export const SignIn = ({ ui, title, action, about, error, button, children }: { ui: WebUi; title: string; action: string; about: string; error?: string; button: string; children: Child }) => (
	<Document ui={ui} title={title}>
		<body class="signin">
			<main>
				<form method="post" action={action} class="card">
					<Icon name={ui.mark} size={44} />
					<h1>{title}</h1>
					<p class="about">{about}</p>
					{error && <Problem>{error}</Problem>}
					{children}
					<Button kind="primary">{button}</Button>
				</form>
			</main>
		</body>
	</Document>
);
