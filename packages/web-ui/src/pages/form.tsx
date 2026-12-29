// Forms: their fields, which show again what was typed when the form is refused.
import { createContext, useContext, type Child } from "hono/jsx";
import { Icon, type IconName } from "./icons";
import { Button, Callout, classes, type ButtonKind } from "./pieces";
import { linksOf, textOf, View, type Typed } from "./request";

/** The refused form the fields are in, if they are in one. */
const Refused = createContext<Typed | undefined>(undefined);

/** Whether the form that is sent to `action` was refused just now: what it is folded into has to be open. */
export const useRefused = (action: string): boolean => useContext(View).typed?.action === action;

/** What is wrong with a form, above its fields. It takes the focus, so that the browser scrolls to it. */
export const Problem = ({ children, focus }: { children: Child; focus?: boolean }) => (
	<p class="refused" role="alert" {...(focus && { tabindex: -1, autofocus: true })}>
		<Icon name="alert" />
		<span>{children}</span>
	</p>
);

/**
 * A form with text to write. The browser keeps its text areas until they are saved. `back`: come back to this page.
 * `saves`: settings, saved as soon as one is changed; its button is only for a browser without scripts.
 */
export function Form({ action, files, back, card, saves, children }: { action: string; files?: boolean; back?: boolean; card?: boolean; saves?: boolean; children: Child }) {
	const { typed, path } = useContext(View);
	const refused = typed?.action === action ? typed : undefined;
	if (refused) refused.placed = true;
	return (
		<form method="post" action={action} enctype={files ? "multipart/form-data" : undefined} data-keep={action} data-saves={saves} class={classes("form", card && "card pad")}>
			{back && <input type="hidden" name="back" value={path} />}
			{refused?.error && <Problem focus>{refused.error}</Problem>}
			<Refused.Provider value={refused}>{children}</Refused.Provider>
		</form>
	);
}

/** A form that is only a button. If it is refused, the page it was on says why. */
export function Act({ action, label, kind = "secondary", icon, fields = {} }: { action: string; label: string; kind?: ButtonKind; icon?: IconName; fields?: Record<string, string> }) {
	const { path } = useContext(View);
	return (
		<form method="post" action={action}>
			{Object.entries({ back: path, ...fields }).map(([name, value]) => (
				<input type="hidden" name={name} value={value} />
			))}
			<Button kind={kind} icon={icon}>
				{label}
			</Button>
		</form>
	);
}

/** Something switched on and off where it stands, like a star. It changes at once; `fields` say what a press asks for, `name` is what for. */
export function Toggle({ action, icon, name, on, fields }: { action: string; icon: IconName; name: string; on: boolean; fields: (on: boolean) => Record<string, string> }) {
	const { path } = useContext(View);
	return (
		<form method="post" action={action} class="toggle" data-toggle={JSON.stringify([fields(true), fields(false)])}>
			{Object.entries({ back: path, ...fields(!on) }).map(([field, value]) => (
				<input type="hidden" name={field} value={value} />
			))}
			<button aria-pressed={on ? "true" : "false"} aria-label={name}>
				<Icon name={icon} size={22} filled />
			</button>
		</form>
	);
}

/** Fields that belong together, with what they are for: beside them where there is room, above them elsewhere. */
export const Group = ({ title, about, id, children }: { title: string; about?: Child; id?: string; children: Child }) => (
	<section class="group" id={id}>
		<div class="what">
			<h2>{title}</h2>
			{about && <p>{about}</p>}
		</div>
		<div class="card pad">{children}</div>
	</section>
);

/** The end of a form: the button that sends it, and the way out without doing so. */
export const FormEnd = ({ save, icon = "check", cancel }: { save: string; icon?: IconName; cancel?: string }) => (
	<div class="actions form-end">
		<Button kind="primary" icon={icon}>
			{save}
		</Button>
		{cancel && <Button href={cancel}>Cancel</Button>}
	</div>
);

interface FieldProps {
	name: string;
	label: string;
	value?: string | null;
	hint?: Child;
	required?: boolean;
}

function useValue(name: string, value: string | null | undefined): string {
	const refused = useContext(Refused);
	return refused ? textOf(refused.values, name) : (value ?? "");
}

interface LineProps extends FieldProps {
	type?: string;
	placeholder?: string;
	maxlength?: number;
	pattern?: string;
	/** Of a number. */
	min?: string;
	step?: string;
	inputmode?: "decimal" | "numeric" | "url";
	autocomplete?: string;
	autocapitalize?: "none";
	autofocus?: boolean;
	/** One line that can be long, like a name: the field grows instead of hiding a part. Read it with `lineOf`. */
	wraps?: boolean;
}

export function Line({ name, label, value, hint, wraps, ...rest }: LineProps) {
	const kept = useValue(name, value);
	// A password or key that was refused is typed again rather than sent back in the page.
	const text = rest.type === "password" ? "" : kept;
	return (
		<label class="field">
			<span class="label">{label}</span>
			{wraps ? (
				<textarea name={name} rows={1} data-line autocomplete="off" {...rest}>
					{text}
				</textarea>
			) : (
				<input name={name} value={text} autocomplete="off" {...rest} />
			)}
			{hint && <small>{hint}</small>}
		</label>
	);
}

/** Fields beside each other where there is room. */
export const Beside = ({ children }: { children: Child }) => <div class="beside">{children}</div>;

/** How words can be marked, as `Marked` shows them. */
const PENS = [
	["hl", "Highlight"],
	["ul", "Underline"],
	["circle", "Circle"],
	["b", "Bold"],
	["", "No mark"],
] as const;

/** Room for long text. `marks`: selected words can be marked, with buttons where scripts run. */
export function Area({ name, label, value, hint, rows = 8, required, marks }: FieldProps & { rows?: number; marks?: boolean }) {
	return (
		<div class="field">
			<label>
				<span class="label">{label}</span>
				{/* The first newline of a textarea is dropped by the browser, so one is added. */}
				<textarea name={name} rows={rows} required={required}>
					{`\n${useValue(name, value)}`}
				</textarea>
			</label>
			{marks && (
				<div class="pens js" role="group" aria-label="Mark the selected words">
					{PENS.map(([pen, word]) => (
						<button type="button" class="button" data-pen={pen}>
							{pen ? <mark class={pen}>{word}</mark> : word}
						</button>
					))}
				</div>
			)}
			{hint && <small>{hint}</small>}
		</div>
	);
}

export type Answers = readonly (readonly [string, string])[];
/** Answers in groups, each under a name. */
export interface AnswerGroup {
	group: string;
	options: Answers;
}

/** One of a few answers. `inside`: fields that only one of them (`of`) needs, shown while it is chosen. */
export function Choice({ name, label, value, options, hint, required, inside }: FieldProps & { options: readonly (Answers[number] | AnswerGroup)[]; inside?: { of: string; fields: Child } }) {
	const chosen = useValue(name, value);
	const answers = (list: Answers) =>
		list.map(([id, text]) => (
			<option value={id} selected={id === chosen} data-inside={id === inside?.of ? "" : undefined}>
				{text}
			</option>
		));
	const field = (
		<label class="field">
			<span class="label">{label}</span>
			<span class="select">
				<select name={name} required={required}>
					{options.map((o) => ("group" in o ? <optgroup label={o.group}>{answers(o.options)}</optgroup> : answers([o])))}
				</select>
				<Icon name="down" size={18} />
			</span>
			{hint && <small>{hint}</small>}
		</label>
	);
	return inside ? (
		<>
			{field}
			<div class="inside">{inside.fields}</div>
		</>
	) : (
		field
	);
}

/** One of a few pictures, like a colour or an emoji: a `Disc` each. `label` is what a screen reader says for it. */
export function Pictures({ name, label, value, options }: { name: string; label: string; value: string; options: readonly { id: string; label: string; picture: Child }[] }) {
	const chosen = useValue(name, value);
	return (
		<fieldset class="pictures">
			<legend class="label">{label}</legend>
			{options.map((o) => (
				<label title={o.label}>
					<input class="unseen" type="radio" name={name} value={o.id} checked={o.id === chosen} aria-label={o.label} />
					{o.picture}
				</label>
			))}
		</fieldset>
	);
}

/**
 * A few short answers beside each other. `many`: any number of them, all equally wide. `reveals`: with this one chosen the
 * {@link Revealed} fields of the same card are there.
 */
export function ChipChoice({ name, label, value, options, many, hint, reveals }: { name: string; label: string; value: readonly string[]; options: Answers; many?: boolean; hint?: Child; reveals?: string }) {
	const refused = useContext(Refused);
	const chosen = refused ? refused.values.getAll(name) : value;
	return (
		<fieldset class={classes("chip-choice", many && "even")}>
			<legend class="label">{label}</legend>
			<div>
				{options.map(([id, text]) => (
					<label>
						<input class={id === reveals ? "reveals" : undefined} type={many ? "checkbox" : "radio"} name={name} value={id} checked={chosen.includes(id)} required={!many} />
						<span>{text}</span>
					</label>
				))}
			</div>
			{hint && <small>{hint}</small>}
		</fieldset>
	);
}
export const Revealed = ({ children }: { children: Child }) => <div class="revealed">{children}</div>;

/** Answers that need explaining, each with what it means. `many`: any number of them, as switches or (`ticks`) as things to tick. `flow`: short ones beside each other. */
export function Options({
	name,
	label,
	value,
	options,
	many,
	ticks,
	flow,
	hideLabel,
}: {
	name: string;
	label: string;
	value: readonly string[];
	many?: boolean;
	ticks?: boolean;
	flow?: boolean;
	/** The heading above says it already. */
	hideLabel?: boolean;
	/** `inside`: fields that only this answer needs, shown while it is chosen. Hidden ones are sent too, so they may not be `required`. */
	options: readonly { id: string; label: string; meaning?: string; inside?: Child }[];
}) {
	const refused = useContext(Refused);
	const chosen = refused ? refused.values.getAll(name) : value;
	const switches = many && !ticks;
	return (
		<fieldset class={classes("options", switches && "switches", flow && "flow")}>
			<legend class={hideLabel ? "unseen" : "label"}>{label}</legend>
			{options.map((o) => (
				<>
					<label class="option">
						<input type={many ? "checkbox" : "radio"} role={switches ? "switch" : undefined} name={name} value={o.id} checked={chosen.includes(o.id)} required={!many} />
						<span>
							<b>{o.label}</b>
							{o.meaning && <small>{o.meaning}</small>}
						</span>
					</label>
					{o.inside && <div class="inside">{o.inside}</div>}
				</>
			))}
		</fieldset>
	);
}

/** Links with what they are called: the ones there are and room for more. `kinds`: what each can lead to. Emptying an address removes the link. Read with `linksOf`. */
export function LinkFields({ value, room = 2, kinds }: { value: readonly { label: string; url: string; kind?: string }[]; room?: number; kinds?: Answers }) {
	const refused = useContext(Refused);
	const rows: typeof value = refused ? linksOf(refused.values, (url) => url) : value;
	return (
		<fieldset class="links">
			<legend class="label">Links</legend>
			{[...rows, ...Array.from({ length: room }, (): (typeof value)[number] => ({ label: "", url: "" }))].map((l) => (
				<div>
					<input name="linkLabel" value={l.label} placeholder="Name" aria-label="Name of the link" autocomplete="off" />
					<input name="linkUrl" value={l.url} placeholder="https://" aria-label="Address of the link" autocomplete="off" inputmode="url" />
					{kinds && (
						<span class="select">
							<select name="linkKind" aria-label="What the link leads to">
								{kinds.map(([id, name]) => (
									<option value={id} selected={id === (l.kind ?? "")}>
										{name}
									</option>
								))}
							</select>
							<Icon name="down" size={18} />
						</span>
					)}
				</div>
			))}
			<small>Empty an address to remove its link.</small>
		</fieldset>
	);
}

/** A file to choose. */
export const FileField = ({ name, label, hint }: { name: string; label: string; hint?: Child }) => (
	<label class="field">
		<span class="label">{label}</span>
		<input type="file" name={name} required />
		{hint && <small>{hint}</small>}
	</label>
);

export interface SearchProps {
	/** The page that shows what was found; the words are its `q`. */
	action: string;
	/** "Search jobs" */
	label: string;
	value?: string;
	/** What else that page keeps, like the tab it is on. */
	fields?: Record<string, string>;
}

export const SearchBox = ({ action, label, value, fields = {} }: SearchProps) => (
	<form method="get" action={action} role="search" class="search">
		{Object.entries(fields).map(([name, v]) => (
			<input type="hidden" name={name} value={v} />
		))}
		<button aria-label={label}>
			<Icon name="search" />
		</button>
		<input type="search" name="q" value={value} placeholder={label} aria-label={label} />
	</form>
);

/** What was typed into a form that isn't on the page any more. */
export function LostText() {
	const { typed } = useContext(View);
	if (!typed || typed.placed) return null;
	const texts = [...typed.values].filter(([name, v]) => typeof v === "string" && v.includes(" ") && name !== "back") as [string, string][];
	if (!texts.length) return null;
	return (
		<section class="card pad">
			<h2>What you wrote</h2>
			<Callout tone="yellow">It wasn't saved. Copy it if you still need it.</Callout>
			{texts.map(([name, text]) => (
				<textarea readonly rows={6} aria-label={name}>
					{`\n${text}`}
				</textarea>
			))}
		</section>
	);
}
