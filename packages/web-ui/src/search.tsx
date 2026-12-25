/** Search on a web page: the filter chips and the agentic search ("Search with AI"). Styles in styles.ts, behaviour in client.ts. */
import { convert, formatDate, monthName, parseIso, type CalDate, type Calendar } from "@coco/calendar";
import type { Child } from "hono/jsx";
import { Icon } from "./icons";
import { DATE_PRESETS, dateLabel, filterParams, hasFilters, type Filters } from "./search-filters";

export const Hidden = ({ values }: { values: Record<string, string> }) => (
	<>
		{Object.entries(values).map(([name, value]) => (
			<input type="hidden" name={name} value={value} />
		))}
	</>
);

/** A window that opens over the page from a button with `popovertarget`, with or without a script. */
function Picker({ id, title, children }: { id: string; title: string; children: Child }) {
	return (
		<div class="dialog picker" popover="auto" id={id} aria-label={title}>
			<header>
				<h2>{title}</h2>
				<button type="button" class="icon-btn" popovertarget={id} popovertargetaction="hide" aria-label="Close" title="Close">
					<Icon name="close" />
				</button>
			</header>
			{children}
		</div>
	);
}

export interface ChipOption {
	label: string;
	href: string;
	active?: boolean;
}

/** A chip that opens a picker; an active one is tinted and has an X that removes the filter. */
function ChoiceChip({ id, title, label, clear, children }: { id: string; title: string; label: string; clear?: string; children: Child }) {
	return (
		<>
			<span class={clear === undefined ? "chip" : "chip on"}>
				<button type="button" popovertarget={id}>
					{label}
				</button>
				{clear !== undefined && (
					<a href={clear} aria-label={`Remove filter: ${title}`} title="Remove filter">
						<Icon name="close" />
					</a>
				)}
			</span>
			<Picker id={id} title={title}>
				{children}
			</Picker>
		</>
	);
}

const Toggle = ({ label, on, href }: { label: string; on: boolean; href: string }) => (
	<a class={on ? "chip on" : "chip"} href={href} aria-label={on ? `Remove filter: ${label}` : undefined}>
		<span>{label}</span>
		{on && <Icon name="close" />}
	</a>
);

const Options = ({ options }: { options: ChipOption[] }) => (
	<div class="options">
		{options.map((o) => (
			<a class="nav-item" href={o.href} aria-current={o.active ? "true" : undefined}>
				{o.label}
			</a>
		))}
	</div>
);

const range = (from: number, count: number) => Array.from({ length: count }, (_, i) => from + i);

/** The chosen day in the other calendar (`day`: the input's name, or the prefix of its three); coco.js keeps it current. */
function OtherDay({ day, cal, value }: { day: string; cal: Calendar; value: string }) {
	const other = cal === "gregorian" ? "jalali" : "gregorian";
	const date = value ? parseIso(value) : null;
	return (
		<output class="other-day" data-day={day} data-cal={cal}>
			{date ? formatDate(other, convert(date, "gregorian", other)) : ""}
		</output>
	);
}

/** A Shamsi day as three choices, starting at `value` (a Gregorian day) or empty. */
function JalaliDay({ label, prefix, value, year }: { label: string; prefix: string; value: string; year: number }) {
	const [y, m, d] = value.split("-").map(Number);
	const at: CalDate | null = value ? convert({ y: y!, m: m!, d: d! }, "gregorian", "jalali") : null;
	const select = (name: string, unit: string, values: number[], chosen: number | undefined, text: (v: number) => string) => (
		<select class="input" name={prefix + name} aria-label={`${label}: ${unit}`}>
			<option value="">{unit}</option>
			{values.map((v) => (
				<option value={String(v)} selected={v === chosen}>
					{text(v)}
				</option>
			))}
		</select>
	);
	return (
		<fieldset class="shamsi">
			<legend>{label}</legend>
			{select("d", "Day", range(1, 31), at?.d, String)}
			{select("m", "Month", range(1, 12), at?.m, (v) => monthName("jalali", v))}
			{select("y", "Year", range(0, 20).map((i) => year - i), at?.y, String)}
			<OtherDay day={prefix} cal="jalali" value={value} />
		</fieldset>
	);
}

export interface FilterBarProps {
	filters: Filters;
	/** The page showing the list with these filters instead. */
	href: (filters: Filters) => string;
	/** Where the pickers' forms go (GET), and what they keep besides the filters (the typed words). */
	action: string;
	keep: Record<string, string>;
	/** Names, numbers or addresses to suggest for the contact filter. */
	contacts: string[];
	today: CalDate;
	/** The app's own container (phone line, account), when there is more than one. */
	container?: { title: string; label: string; clear?: string; options: ChipOption[] };
}

/** The chips wait behind a button until something is searched for or filtered. */
export function FilterBar({ filters: f, href, action, keep, contacts, today, container }: FilterBarProps) {
	const set = (change: Partial<Filters>) => href({ ...f, ...change });
	const noDate = { date: "" as const, from: "", until: "" };
	const others = (without: Partial<Filters>) => ({ ...keep, ...filterParams({ ...f, ...without }) });
	const thisYear = convert(today, "gregorian", "jalali").y;
	return (
		<details class="filters" open={hasFilters(f) || !!keep.q}>
			<summary class="icon-btn" aria-label="Filters" title="Filters">
				<Icon name="filter" />
			</summary>
			<div class="chips" role="group" aria-label="Filters">
				<ChoiceChip id="filter-date" title="Date" label={dateLabel(f)} clear={f.date ? set(noDate) : undefined}>
					<Options options={[{ label: "Any time", href: set(noDate), active: !f.date }, ...DATE_PRESETS.map(([id, label]) => ({ label, href: set({ ...noDate, date: id }), active: f.date === id }))]} />
					<details class="custom" name="filter-range" open={f.date === "custom"}>
						<summary>Custom range (Gregorian)</summary>
						<form class="stack" method="get" action={action}>
							<Hidden values={{ ...others(noDate), date: "custom" }} />
							<label class="field">
								<span>From</span>
								<input class="input" type="date" name="from" value={f.from} />
								<OtherDay day="from" cal="gregorian" value={f.from} />
							</label>
							<label class="field">
								<span>Until</span>
								<input class="input" type="date" name="until" value={f.until} />
								<OtherDay day="until" cal="gregorian" value={f.until} />
							</label>
							<button class="btn primary">Show</button>
						</form>
					</details>
					<details class="custom" name="filter-range">
						<summary>Custom range (Shamsi)</summary>
						<form class="stack" method="get" action={action}>
							<Hidden values={{ ...others(noDate), date: "custom", cal: "jalali" }} />
							<JalaliDay label="From" prefix="s" value={f.from} year={thisYear} />
							<JalaliDay label="Until" prefix="e" value={f.until} year={thisYear} />
							<button class="btn primary">Show</button>
						</form>
					</details>
				</ChoiceChip>
				<ChoiceChip id="filter-with" title="Contact" label={f.with || "Contact"} clear={f.with ? set({ with: "" }) : undefined}>
					<form class="stack" method="get" action={action}>
						<Hidden values={others({ with: "" })} />
						<label class="field">
							<span>Name or number</span>
							<input class="input" name="with" value={f.with} dir="auto" autocomplete="off" required />
						</label>
						<button class="btn primary">Show</button>
					</form>
					<Options options={[...new Set(contacts)].slice(0, 8).map((c) => ({ label: c, href: set({ with: c }), active: f.with === c }))} />
				</ChoiceChip>
				<Toggle label="Sent" on={f.is === "sent"} href={set({ is: f.is === "sent" ? "" : "sent" })} />
				<Toggle label="Received" on={f.is === "received"} href={set({ is: f.is === "received" ? "" : "received" })} />
				<Toggle label="Unread" on={f.unread} href={set({ unread: !f.unread })} />
				{container && (
					<ChoiceChip id="filter-container" title={container.title} label={container.label} clear={container.clear}>
						<Options options={container.options} />
					</ChoiceChip>
				)}
			</div>
		</details>
	);
}

// ---------- Agentic search ----------

/** Starts the agentic search: a POST (a reload or a prefetch never spends money); coco.js shows its progress. */
export function AiButton({ action, values, label = "Search with AI", primary }: { action: string; values: Record<string, string>; label?: string; primary?: boolean }) {
	return (
		<form class={primary ? "ai-start" : "ai-top"} method="post" action={action} data-agent>
			<Hidden values={values} />
			<button class={primary ? "btn primary" : "ai-row"}>
				<Icon name="sparkle" />
				{label}
			</button>
		</form>
	);
}

/** A preview with its highlighted `[start, end)` ranges (UTF-16 units), as the server sent them. */
export function Highlighted({ text, ranges }: { text: string; ranges: readonly (readonly [number, number])[] }) {
	const parts: Child[] = [];
	let at = 0;
	for (const [start, end] of ranges) {
		if (start < at || end <= start || end > text.length) continue;
		parts.push(text.slice(at, start), <mark>{text.slice(start, end)}</mark>);
		at = end;
	}
	parts.push(text.slice(at));
	return <>{parts}</>;
}
