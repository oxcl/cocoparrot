/** The building blocks of every Coco web page, for Hono JSX. Their look is in styles.ts, their behaviour in client.ts. */
import { raw } from "hono/html";
import type { Child } from "hono/jsx";
import { Icon, type IconName } from "./icons";
import { Hidden } from "./search";
import { tintOf } from "./theme";

export { Icon };

/** The app's icon, a plain line drawing (`mark`), beside its name. */
export function Brand({ app, mark, href }: { app: string; mark: IconName; href?: string }) {
	return href ? (
		<a class="brand" href={href}>
			<Icon name={mark} />
			{app}
		</a>
	) : (
		<span class="brand">
			<Icon name={mark} />
			{app}
		</span>
	);
}

/** Keeps the `data-live` parts of a page up to date (docs/SHARED.md §13). */
export interface LivePage {
	/** The route of the app's live socket. */
	path: string;
	/** The time (ms) from before the page's data was read: what changed after it is asked for again. */
	since: number;
}

/** The document around every page. `icon` is the app's own tab icon. */
export function Page(props: { title: string; app: string; icon: string; live?: LivePage; children: Child }) {
	return (
		<>
			{raw("<!DOCTYPE html>")}
			<html lang="en">
				<head>
					<meta charset="utf-8" />
					<meta name="viewport" content="width=device-width, initial-scale=1" />
					<title>{`${props.title} · ${props.app}`}</title>
					<link rel="icon" href={props.icon} />
					<link rel="stylesheet" href="/coco.css" />
					<script src="/coco.js" defer />
				</head>
				<body data-changes={props.live?.path} data-since={props.live?.since}>
					{props.children}
				</body>
			</html>
		</>
	);
}

// ---------- App shell ----------

export interface NavItem {
	href: string;
	label: string;
	/** What stands in front: an icon, or a coloured dot for things of the person's own (labels, phone lines). */
	icon?: IconName;
	dot?: { name: string; hollow?: boolean };
	sub?: string;
	count?: number;
	active?: boolean;
}

export interface NavGroup {
	title?: string;
	items: NavItem[];
	/** Shown when there are no items. */
	empty?: string;
}

export interface Search {
	action: string;
	placeholder: string;
	value?: string;
	/** Parameters a new search keeps (the filters). */
	keep?: Record<string, string>;
}

/**
 * Sidebar (brand, main button, sections) and top bar (search, account) around a page. On narrow screens the sidebar
 * slides in (with or without a script), and on phones the main button also floats over the list. With a `dialog` the rest of the page can't be
 * reached until it is closed.
 */
export function AppShell(props: {
	app: string;
	mark: IconName;
	action?: { href: string; label: string; icon: IconName };
	nav: NavGroup[];
	search?: Search;
	account: { name: string; menu: Child };
	dialog?: Child;
	children: Child;
}) {
	return (
		<>
			<div class="shell" inert={props.dialog ? true : undefined}>
				<aside class="side">
					<Brand app={props.app} mark={props.mark} href="/" />
					{props.action && (
						<a class="btn primary" href={props.action.href}>
							<Icon name={props.action.icon} />
							{props.action.label}
						</a>
					)}
					<nav id="nav" data-live aria-label={props.app}>
						{props.nav.map((g) => (
							<div class="nav-group">
								{g.title && <h3>{g.title}</h3>}
								{g.items.length === 0 && g.empty && <p class="muted small">{g.empty}</p>}
								{g.items.map((i) => (
									<NavLink {...i} />
								))}
							</div>
						))}
					</nav>
				</aside>
				<div class="main">
					<header class="topbar">
						<details class="nav-toggle">
							<summary class="icon-btn" aria-label="Menu">
								<Icon name="menu" />
							</summary>
						</details>
						<Brand app={props.app} mark={props.mark} href="/" />
						{props.search && <SearchField {...props.search} />}
						{props.action && (
							<a class="btn primary top-action" href={props.action.href}>
								<Icon name={props.action.icon} />
								{props.action.label}
							</a>
						)}
						<Menu label={`Account: ${props.account.name}`} button={<Avatar name={props.account.name} />}>
							{props.account.menu}
						</Menu>
					</header>
					{props.children}
					{props.action && (
						<a class="btn primary fab" href={props.action.href} aria-label={props.action.label} title={props.action.label}>
							<Icon name={props.action.icon} />
						</a>
					)}
				</div>
			</div>
			{props.dialog}
		</>
	);
}

function NavLink(i: NavItem) {
	return (
		<a class="nav-item" href={i.href} aria-current={i.active ? "page" : undefined}>
			{i.icon ? <Icon name={i.icon} /> : <Dot name={i.dot?.name ?? i.label} hollow={i.dot?.hollow} />}
			<span>
				{i.label}
				{i.sub && <small>{i.sub}</small>}
			</span>
			{!!i.count && <span class="count">{i.count}</span>}
		</a>
	);
}

/** A list and what it opens, side by side; on phones only `open` is shown. */
export function Panes({ list, detail, open }: { list: Child; detail: Child; open: "list" | "detail" }) {
	return (
		<main class="panes" data-open={open}>
			<section class="pane">{list}</section>
			<section class="pane">{detail}</section>
		</main>
	);
}

/** A page of cards (settings, forms). */
export const CardPage = ({ children }: { children: Child }) => <main class="page">{children}</main>;

/** Opens under its button; closes on a tap elsewhere and on Escape. */
export function Menu({ label, button, children }: { label: string; button: Child; children: Child }) {
	return (
		<details class="menu">
			<summary aria-label={label} title={label}>
				{button}
			</summary>
			<div>{children}</div>
		</details>
	);
}

export function SearchField({ action, placeholder, value, keep = {} }: Search) {
	return (
		<form class="search" method="get" action={action} role="search">
			<Hidden values={keep} />
			<Icon name="search" />
			<input class="input" type="search" name="q" value={value} placeholder={placeholder} aria-label={placeholder} dir="auto" />
		</form>
	);
}

// ---------- Small things ----------

/** An icon-only button; `label` is its name for screen readers and its tooltip. */
export function IconButton(props: { icon: IconName; label: string; filled?: boolean; confirm?: string; confirmAction?: string }) {
	return (
		<button class="icon-btn" aria-label={props.label} title={props.label} data-confirm={props.confirm} data-confirm-action={props.confirmAction}>
			<Icon name={props.icon} filled={props.filled} />
		</button>
	);
}

/** Initials on the one quiet colour everyone has; a person for phone numbers, which have none. */
export function Avatar({ name }: { name: string }) {
	const initials = name.match(/\p{L}+/gu)?.map((w) => [...w][0]);
	return (
		<span class="avatar" aria-hidden="true">
			{initials ? initials.length > 1 ? initials[0] + initials[initials.length - 1] : initials[0] : <Icon name="user" />}
		</span>
	);
}

/** A label: a pale colour with darker text of the same colour, or grey for plain facts (`quiet`). */
export const Pill = ({ children, quiet }: { children: string; quiet?: boolean }) => (
	<span class={quiet ? "pill" : `pill tint-${tintOf(children)}`}>{children}</span>
);

export const Dot = ({ name, hollow }: { name: string; hollow?: boolean }) => (
	<span class={`dot tint-${tintOf(name)}${hollow ? " hollow" : ""}`} aria-hidden="true" />
);

/** A moment, shown in the reader's time zone by coco.js; `short` for lists. */
export function Time({ ms, short }: { ms: number; short?: boolean }) {
	const iso = new Date(ms).toISOString();
	return (
		<time datetime={iso} class={short ? "short" : undefined}>
			{iso.replace("T", " ").slice(0, 16)} UTC
		</time>
	);
}

export function Field({ label, children }: { label: string; children: Child }) {
	return (
		<label class="field">
			<span>{label}</span>
			{children}
		</label>
	);
}

// ---------- Lists, cards ----------

/** One row of a list: avatar, name and time, a preview of up to two lines, then its labels. */
/** `full` shows all of `text` (a preview chosen to be read whole). */
export function ListRow(props: { href: string; name: string; time: number; unread?: number; selected?: boolean; text: Child; full?: boolean; meta?: Child }) {
	const { unread = 0 } = props;
	return (
		<a class={unread ? "row unread" : "row"} href={props.href} aria-current={props.selected ? "true" : undefined}>
			<Avatar name={props.name} />
			<div class="row-main">
				<div class="row-top">
					<b dir="auto">{props.name}</b>
					<Time ms={props.time} short />
				</div>
				<div class="row-bottom">
					<span class={props.full ? "row-text full" : "row-text"} dir="auto">
						{props.text}
					</span>
					{unread > 0 && (
						<span class={unread > 1 ? "unread-mark count" : "unread-mark"} role="img" aria-label={`${unread} unread`}>
							{unread > 1 ? (unread > 99 ? "99+" : unread) : ""}
						</span>
					)}
				</div>
				{props.meta && <div class="row-meta">{props.meta}</div>}
			</div>
		</a>
	);
}

export function Card({ title, children }: { title?: string; children: Child }) {
	return (
		<section class="card">
			{title && <h2>{title}</h2>}
			{children}
		</section>
	);
}

/** One line of a card: a thing with its facts, and what can be done with it at the end. */
export function Item({ title, facts = [], actions }: { title: Child; facts?: Child[]; actions?: Child }) {
	return (
		<div class="item">
			<div class="item-main">
				<b>{title}</b>
				{facts.map((f) => (
					<div class="muted">{f}</div>
				))}
			</div>
			{actions && <div class="actions">{actions}</div>}
		</div>
	);
}

export function EmptyState({ children }: { children: Child }) {
	return (
		<div class="empty">
			<p>{children}</p>
		</div>
	);
}

// ---------- Over the page ----------

/** A window over the page (an AppShell's `dialog`). Its X and Escape follow `closeHref`. */
export function Dialog({ title, closeHref, children }: { title: string; closeHref: string; children: Child }) {
	return (
		<div class="scrim">
			<section class="dialog" role="dialog" aria-modal="true" aria-labelledby="dialog-title">
				<header>
					<h1 id="dialog-title">{title}</h1>
					<a class="icon-btn" href={closeHref} data-close aria-label="Close" title="Close">
						<Icon name="close" />
					</a>
				</header>
				{children}
			</section>
		</div>
	);
}

/** Says what just happened. */
export function Toast({ children }: { children: string }) {
	return (
		<div class="toast" role="status">
			<Icon name="check" />
			<span>{children}</span>
			<button type="button" class="icon-btn" aria-label="Close">
				<Icon name="close" />
			</button>
		</div>
	);
}

/** The one card of a page outside the app: signing in, the second step, an error. */
export function Gate({ app, mark, lead, error, children }: { app: string; mark: IconName; lead?: Child; error?: string; children: Child }) {
	return (
		<main class="gate">
			<div class="card stack">
				<Brand app={app} mark={mark} />
				{lead && <p class="lead">{lead}</p>}
				{error && (
					<p class="error" role="alert">
						{error}
					</p>
				)}
				{children}
			</div>
		</main>
	);
}

/** Signing in to an app with a Coco account: posts `username` and `password` to /login. */
export function SignInPage({ app, mark, icon, error }: { app: string; mark: IconName; icon: string; error?: string }) {
	return (
		<Page title="Sign in" app={app} icon={icon}>
			<Gate app={app} mark={mark} lead="Sign in with your Coco account" error={error}>
				<form class="stack" method="post" action="/login">
					<Field label="Username">
						<input class="input" name="username" autocomplete="username" autocapitalize="none" required autofocus />
					</Field>
					<Field label="Password">
						<input class="input" name="password" type="password" autocomplete="current-password" required />
					</Field>
					<button class="btn primary">Sign in</button>
				</form>
			</Gate>
		</Page>
	);
}

/** The second step: posts `mfaToken` and `code` to /login/mfa. */
export function MfaPage({ app, mark, icon, mfaToken, error }: { app: string; mark: IconName; icon: string; mfaToken: string; error?: string }) {
	return (
		<Page title="Two-step verification" app={app} icon={icon}>
			<Gate app={app} mark={mark} lead="Enter the 6-digit code from your authenticator app, or a recovery code." error={error}>
				<form class="stack" method="post" action="/login/mfa">
					<input type="hidden" name="mfaToken" value={mfaToken} />
					<Field label="Code">
						<input class="input" name="code" autocomplete="one-time-code" autocapitalize="none" required autofocus />
					</Field>
					<button class="btn primary">Verify</button>
				</form>
			</Gate>
		</Page>
	);
}
