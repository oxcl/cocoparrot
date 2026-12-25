// Lists whose items can be opened and ticked, and what is done with the ticked ones (DESIGN.md "Selecting"). Ticking,
// "All" and every action work without scripts; with them a long press ticks too and nothing is loaded again.
import type { Child } from "hono/jsx";
import { Icon, type IconName } from "./icons";
import { Avatar, classes } from "./pieces";

/** The form that holds what is ticked: the ticks are outside it and name it. */
const CHOSEN = "chosen";

/** Pages of one place, like the lists a job can be in. The open one is underlined. */
export const TabLinks = ({ label, tabs }: { label: string; tabs: readonly { href: string; label: string; count?: number; current: boolean }[] }) => (
	<nav class="tab-links" aria-label={label}>
		{tabs.map((t) => (
			<a href={t.href} aria-current={t.current ? "true" : undefined}>
				{t.label}
				{t.count !== undefined && <span class="count">{t.count}</span>}
			</a>
		))}
	</nav>
);

/** Few choices of what to show, as pills: the chosen one is tinted. */
export const Chips = ({ label, chips }: { label: string; chips: readonly { href: string; label: string; current: boolean }[] }) => (
	<nav class="chips" aria-label={label}>
		{chips.map((t) => (
			<a href={t.href} aria-current={t.current ? "true" : undefined}>
				{t.label}
			</a>
		))}
	</nav>
);

/** The top of a list: what it is and its tabs. `level` 2 on the page of what is open in it. */
export const ListHead = ({ title, level = 1, children }: { title: string; level?: 1 | 2; children?: Child }) => {
	const Heading = `h${level}` as const;
	return (
		<div class="list-head">
			<Heading>{title}</Heading>
			{children}
		</div>
	);
};

export const PickList = ({ children }: { children: Child }) => <ul class="pick-list">{children}</ul>;

/** Items that belong together, in one block with their name in a strip at its top (DESIGN.md "The look"). `level` of the name as a heading. */
export const PickGroup = ({ title, level = 2, children }: { title: string; level?: 2 | 3; children: Child }) => {
	const Heading = `h${level}` as const;
	return (
		<section class="pick-group">
			<Heading>{title}</Heading>
			<PickList>{children}</PickList>
		</section>
	);
};

interface PickItemProps {
	/** What is sent for it as `ids`. Items with the same one are ticked together and count once. */
	id: string;
	href: string;
	title: string;
	/** Before everything else: something to press without opening it, a {@link Toggle}. */
	start?: Child;
	/** What stands at the start until something is ticked: whose first letter, or an {@link IconTile} saying what it is. */
	about: string | { icon: Child };
	/** On the first line, at the end: a date in one or two short lines. */
	time?: Child;
	ticked?: boolean;
	/** `page`: it is what this page is about. `beside`: it is only shown beside the list where there is room. */
	open?: "page" | "beside";
	children?: Child;
}

export const PickItem = ({ id, href, title, start, about, time, ticked, open, children }: PickItemProps) => (
	<li class={classes("pick-item", open && "open")}>
		{start}
		<label class="pick">
			<input type="checkbox" name="ids" value={id} checked={ticked} form={CHOSEN} aria-label={`Select ${title}`} />
			{typeof about === "string" ? <Avatar name={about} /> : about.icon}
			<span class="tick">
				<Icon name="check" />
			</span>
		</label>
		<a href={href} aria-current={open === "page" ? "true" : undefined}>
			<span class="first">
				<b>{title}</b>
				{time}
			</span>
			{children}
		</a>
	</li>
);

/** What to do with what is ticked. It takes the place of the tabs as soon as something is, without scripts too. `all` and `clear` are this page with everything ticked and with nothing. */
export const SelectionBar = ({ action, back, all, clear, children }: { action: string; back: string; all: string; clear: string; children: Child }) => (
	<form id={CHOSEN} method="post" action={action} class="chosen" data-chosen>
		<input type="hidden" name="back" value={back} />
		{/* Return in a text field presses the first button of a form. This one does nothing. */}
		<button disabled hidden></button>
		<div class="which">
			<a href={clear} data-clear aria-label="Unselect all">
				<Icon name="close" />
			</a>
			<output class="js" data-count></output>
			<a href={all} data-all>
				All
			</a>
		</div>
		<div class="what">{children}</div>
	</form>
);

/** One thing to do with them: an icon and a short label. */
export const SelectionAction = ({ icon, label, name, value }: { icon: IconName; label: string; name: string; value: string }) => (
	<button name={name} value={value}>
		<Icon name={icon} />
		{label}
	</button>
);

/** One that needs to ask something first, or the rarer ones: opens a card above the bar. */
export const SelectionMenu = ({ icon, label, children }: { icon: IconName; label: string; children: Child }) => (
	<details class="up" data-menu>
		<summary>
			<Icon name={icon} />
			{label}
		</summary>
		<div class="card pad">{children}</div>
	</details>
);

/** A list beside what is open in it, where there is room for both. `open`: this page is about the open one, so elsewhere only that is shown; else only the list is. */
export const Split = ({ list, open, children }: { list: Child; open: boolean; children?: Child }) => (
	<div class={classes("split", open && "open", !children && "alone")}>
		<div class="list-pane">{list}</div>
		{children && <div class="detail">{children}</div>}
	</div>
);
