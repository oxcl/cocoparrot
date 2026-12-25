// What pages are made of: headings, cards, rows, labels, facts, and what opens in place.
import type { Child } from "hono/jsx";
import { Icon, type IconName } from "./icons";
import { toneOf, type Tone } from "./tones";

export const classes = (...names: (string | false | null | undefined)[]): string => names.filter(Boolean).join(" ");

// ---------- Buttons ----------

/** `primary`: the one thing to do here, filled. `secondary`: everything else, with an accent outline. `danger`: in red. */
export type ButtonKind = "primary" | "secondary" | "danger";

interface ButtonProps {
	children: Child;
	kind?: ButtonKind;
	icon?: IconName;
	/** Leads to a page instead of sending its form. */
	href?: string;
	/** The page is another site's, or a file: it opens beside this one. */
	away?: boolean;
	type?: "submit" | "button";
	name?: string;
	value?: string;
	/** Sends the form here instead. */
	formaction?: string;
	/** Sends it as it is, with fields still to fill in. */
	formnovalidate?: boolean;
	class?: string;
}

export function Button({ children, kind = "secondary", icon, href, away, class: more, ...rest }: ButtonProps) {
	const face = (
		<>
			{icon && <Icon name={icon} size={18} />}
			<span>{children}</span>
		</>
	);
	const name = classes("button", kind, more);
	return href === undefined ? (
		<button class={name} {...rest}>
			{face}
		</button>
	) : (
		<a class={name} href={href} {...(away && { target: "_blank", rel: "noopener noreferrer" })}>
			{face}
		</a>
	);
}

/** Buttons beside each other, wrapping to the next line when there is no room. */
export const Actions = ({ children }: { children: Child }) => <div class="actions">{children}</div>;

// ---------- Labels and pictures ----------

/** A label: a pale pill with darker text of the same hue. It says something (a status, a kind); it isn't pressed. */
export const Pill = ({ tone = "neutral", icon, children }: { tone?: Tone; icon?: IconName; children: Child }) => (
	<span class={`pill ${tone}`}>
		{icon && <Icon name={icon} size={14} />}
		{children}
	</span>
);
export const Pills = ({ children }: { children: Child }) => <div class="pills">{children}</div>;

/** The first letters of a name in a circle, where there is no picture. `words`: how many letters, 1 for a company, 2 for a person. */
export function Avatar({ name, words = 1, size = "m" }: { name: string; words?: 1 | 2; size?: "s" | "m" | "l" }) {
	const parts = name.split(/\s+/).filter((w) => /^[\p{L}\p{N}]/u.test(w));
	const letters = (words === 2 && parts.length > 1 ? [parts[0], parts.at(-1)!] : parts.slice(0, 1)).map((w) => [...w][0].toUpperCase()).join("");
	return (
		<span class={`avatar ${size}`} aria-hidden="true">
			{letters || "?"}
		</span>
	);
}

/** An icon on a pale rounded square: what kind of thing a row or a card is. */
export const IconTile = ({ name, tone = "accent", size = "m" }: { name: IconName; tone?: Tone; size?: "s" | "m" | "l" }) => (
	<span class={`tile ${size} ${tone}`}>
		<Icon name={name} size={size === "l" ? 26 : size === "m" ? 20 : 16} />
	</span>
);

/** An emoji on a pale disc of any colour, which somebody chose for a thing; without one the disc is filled with the colour. */
export const Disc = ({ color, children, size = "m" }: { color: string; children?: string; size?: "m" | "l" }) => (
	<svg class={`disc ${size}`} viewBox="0 0 40 40" aria-hidden="true">
		<circle cx="20" cy="20" r="20" fill={color} fill-opacity={children ? "0.28" : "1"} />
		{children && (
			<text x="20" y="21" font-size="19" text-anchor="middle" dominant-baseline="central">
				{children}
			</text>
		)}
	</svg>
);

// ---------- The parts of a page ----------

export interface Way {
	href: string;
	label: string;
}

export const BackLink = ({ href, label }: Way) => (
	<a class="back" href={href}>
		<Icon name="back" size={18} />
		{label}
	</a>
);

export interface HeadProps {
	/** The page above this one. */
	back?: Way;
	/** A picture before the title. */
	lead?: Child;
	/** What to know about it, below the title. */
	about?: Child;
	/** What can be done with all of it, at the end of the line. */
	actions?: Child;
	children?: Child;
}

/** The top of a page: the way back, what it is, and what can be done with it. `level` 2 where the page has a heading above it. */
export function PageHead({ title, level = 1, back, lead, about, actions, children }: HeadProps & { title: string; level?: 1 | 2 }) {
	const Heading = `h${level}` as const;
	return (
		<header class="page-head">
			{back && <BackLink {...back} />}
			<div class="title">
				{lead}
				<div class="words">
					<Heading>{title}</Heading>
					{about && <div class="about">{about}</div>}
				</div>
				{actions && <div class="actions">{actions}</div>}
			</div>
			{children}
		</header>
	);
}

export const Section = ({ title, id, count, action, children }: { title: string; id?: string; count?: number; action?: Child; children: Child }) => (
	<section id={id}>
		<div class="heading">
			<h2>{title}</h2>
			{count !== undefined && <span class="count">{count}</span>}
			{action && <div class="action">{action}</div>}
		</div>
		{children}
	</section>
);

/** The main part of a page with something smaller beside it where there is room, below it elsewhere. */
export const Columns = ({ aside, children }: { aside: Child; children: Child }) => (
	<div class="columns">
		<div>{children}</div>
		<aside>{aside}</aside>
	</div>
);

export const Card = ({ children, class: more, id }: { children: Child; class?: string; id?: string }) => (
	<div class={classes("card", more)} id={id}>
		{children}
	</div>
);

/** A day like a leaf of a calendar: the month above it, the year below. `main`: the calendar the date is kept in. */
export const DateLeaf = ({ day, month, year, main }: { day: number; month: string; year: number; main?: boolean }) => (
	<span class={classes("leaf", main && "main")}>
		<span class="month">{month}</span>
		<b>{day}</b>
		<span class="year">{year}</span>
	</span>
);
export const DateLeaves = ({ children }: { children: Child }) => <div class="leaves">{children}</div>;

/** Cards of the same kind, two beside each other where there is room. */
export const Tiles = ({ children }: { children: Child }) => <div class="tiles">{children}</div>;

/** The top of a card about someone or something: a picture, the name, what to know at once, and what can be done with it. */
export const CardHead = ({ lead, title, level = 3, end, children }: { lead: Child; title: Child; level?: 2 | 3; end?: Child; children?: Child }) => {
	const Heading = `h${level}` as const;
	return (
		<div class="card-head">
			{lead}
			<div class="words">
				<Heading>{title}</Heading>
				{children}
			</div>
			{end}
		</div>
	);
};

/** A card that opens in place: closed it says what it is about, open it holds everything needed to do it. */
export const OpenCard = ({ lead, title, about, end, open, id, children }: { lead: Child; title: Child; about?: Child; end?: Child; open?: boolean; id?: string; children: Child }) => (
	<details class="card opens" open={open} id={id}>
		<summary>
			{lead}
			<div class="words">
				<b>{title}</b>
				{about}
			</div>
			{end}
			<Icon name="down" />
		</summary>
		<div class="pad">{children}</div>
	</details>
);

/** Small facts on one line, wrapping between them: when, who, where to. */
export const Meta = ({ children }: { children: Child }) => <div class="meta">{children}</div>;

/** What belongs to one day. `level` of the day's heading. */
export const Day = ({ title, level = 2, children }: { title: string; level?: 2 | 3; children: Child }) => {
	const Heading = `h${level}` as const;
	return (
		<div class="day">
			<Heading>{title}</Heading>
			{children}
		</div>
	);
};

/** What changes by itself while the page is open, like what is due now: read again every half minute. Only links and forms go in it. */
export const Live = ({ children }: { children: Child }) => <div data-live>{children}</div>;

/** Rows in one card, with a line between them. */
export const Rows = ({ children }: { children: Child }) => <div class="card rows">{children}</div>;

/** One thing in a list: its picture, its name, whatever is known about it below, and what can be done with it at the end. */
export function Row({ href, lead, title, children, end }: { href?: string; lead?: Child; title: Child; children?: Child; end?: Child }) {
	const inner = (
		<>
			{lead}
			<div class="words">
				<b>{title}</b>
				{children}
			</div>
			{end ? <div class="end">{end}</div> : href && <Icon name="next" size={18} />}
		</>
	);
	return href ? (
		<a class="row" href={href}>
			{inner}
		</a>
	) : (
		<div class="row">{inner}</div>
	);
}

export interface Fact {
	label: string;
	value: Child;
	icon?: IconName;
}

/** What is known, each with what it is called. `long`: whole sentences, one below the other. */
export const Facts = ({ facts, long }: { facts: readonly Fact[]; long?: boolean }) =>
	facts.length ? (
		<dl class={classes("facts", long && "long")}>
			{facts.map((f) => (
				<div>
					{f.icon && <Icon name={f.icon} size={18} />}
					<dt>{f.label}</dt>
					<dd>{f.value}</dd>
				</div>
			))}
		</dl>
	) : null;

/** Something to know before reading on. */
export const Callout = ({ tone = "accent", icon = "info", title, children }: { tone?: Tone; icon?: IconName; title?: Child; children?: Child }) => (
	<div class={`callout ${tone}`}>
		<Icon name={icon} />
		<div>
			{title && <b>{title}</b>}
			{children}
		</div>
	</div>
);

/** A file: its kind, its name, how big it is, and a press opens it. `end`: what else can be done with it. */
export const FileLink = ({ href, name, about, away, tone = "accent", end }: { href: string; name: string; about?: Child; away?: boolean; tone?: Tone; end?: Child }) => (
	<div class="file">
		<a href={href} {...(away && { target: "_blank", rel: "noopener noreferrer" })}>
			<IconTile name="file" tone={tone} />
			<span class="words">
				<b>{name}</b>
				{about && <small>{about}</small>}
			</span>
			<Icon name={away ? "away" : "download"} />
		</a>
		{end}
	</div>
);

// ---------- Text ----------

/** Text as it was written, with its line breaks. `code`: for machines, so every character has the same width. */
export const Prose = ({ children, code }: { children: Child; code?: boolean }) => <div class={classes("prose", code && "code")}>{children}</div>;

/** Text on a line or in a paragraph whose writer marked words: **words**{hl}, {ul}, {circle} or {b}; without one, highlighted. */
export const Marked = ({ children }: { children: string }) => (
	<>{children.split(/(\*\*.+?\*\*(?:\{(?:hl|ul|circle|b)\})?)/).map((part, i) => {
		const [, words, pen = "hl"] = (i % 2 && /^\*\*(.+?)\*\*(?:\{(\w+)\})?$/.exec(part)) || [];
		return words ? <mark class={pen}>{words}</mark> : part;
	})}</>
);

/** Text to take somewhere else. The button works only with scripts, so without them it isn't there. */
export const Copyable = ({ text }: { text: string }) => (
	<div class="copyable">
		<div class="prose" data-text>
			{text}
		</div>
		<button type="button" class="button js" data-copy>
			<Icon name="copy" size={16} />
			<span>Copy</span>
		</button>
	</div>
);

export const isWebAddress = (url: string | null | undefined): url is string => !!url && URL.canParse(url) && /^https?:$/.test(new URL(url).protocol);
export const hostOf = (url: string): string => new URL(url).hostname.replace(/^www\./, "");

/** An address somebody else may have written: a link only if it is a web address, and one that tells the other site nothing. */
export const Away = ({ href, children }: { href: string; children?: Child }) =>
	isWebAddress(href) ? (
		<a href={href} target="_blank" rel="noopener noreferrer">
			{children ?? href}
		</a>
	) : (
		<>{href}</>
	);

/** What a change changed, field by field. `before` is null for what was added, `after` for what was taken away. */
export const Changes = ({ fields }: { fields: readonly { label: string; before: string | null; after: string | null }[] }) => (
	<div class="changes">
		{fields.map((f) => (
			<div>
				<b>{f.label}</b>
				<div class="sides">
					{f.before !== null && (
						<div class="red">
							<small>Before</small>
							<Prose>{f.before}</Prose>
						</div>
					)}
					{f.after !== null && (
						<div class="green">
							<small>After</small>
							<Prose>{f.after}</Prose>
						</div>
					)}
				</div>
			</div>
		))}
	</div>
);

// ---------- What opens in place ----------

/** Something folded away until it is wanted. As a button when it adds something, else as a line, which can have a label at its `end`. */
export const Fold = ({ label, icon, end, open, children, button }: { label: Child; icon?: IconName; end?: Child; open?: boolean; children: Child; button?: boolean }) => (
	<details class="fold" open={open}>
		<summary class={button ? "button" : undefined}>
			{icon && <Icon name={icon} size={18} />}
			<span>{label}</span>
			{end}
			{!button && <Icon name="down" size={18} />}
		</summary>
		<div class="folded">{children}</div>
	</details>
);

/** A button that opens a small card below it, with links or a short form. `end`: the card keeps to the right edge. */
export const Menu = ({ label, icon, face, end, children }: { label: string; icon?: IconName; face?: Child; end?: boolean; children: Child }) => (
	<details class={classes("menu", end && "end")} data-menu>
		{face ? (
			<summary class="face" aria-label={label}>
				{face}
			</summary>
		) : (
			<summary class="button">
				{icon && <Icon name={icon} size={18} />}
				<span>{label}</span>
				<Icon name="down" size={16} />
			</summary>
		)}
		<div class="card">{children}</div>
	</details>
);

/** A line of a menu. */
export const MenuLink = ({ href, icon, children }: { href: string; icon: IconName; children: Child }) => (
	<a class="menu-item" href={href}>
		<Icon name={icon} size={18} />
		{children}
	</a>
);
