// The words of a CV, from the profile and a selection. What may be on it is decided in selection.ts; here is how it is
// said. Never a reference, the visa or the earliest start. docs/jobs/API.md "CV PDF".
import { plainWords } from "../emphasis";
import type { Entry } from "../profile/entries";
import type { Link } from "../validation";
import type { Reach } from "./names";
import { chosen, SECTION_OF, type Section, type Selection, type Source } from "./selection";

/** A text that may lead somewhere. */
export interface Linked {
	text: string;
	url?: string;
}

export interface CvEntry {
	title: string;
	dates: string;
	/** Below the title: where it was, or where to see it. */
	about: Linked[];
	/** Paragraphs above the bullets. */
	text: string[];
	bullets: string[];
}

/** One section. `title` is "" where none is needed. */
export interface Part {
	of: Section;
	title: string;
	paragraphs?: string[];
	entries?: CvEntry[];
	skills?: { name: string; items: string }[];
	/** Short texts beside each other. */
	items?: string[];
}

export interface CvContent {
	name: string;
	/** Below the name: "Backend Developer". */
	headline: string;
	contact: Linked[];
	/** What the file of the photo is named by (profile/photo.ts); left out without one. */
	photo?: string;
	parts: Part[];
	/** When the CV was put together; the date in the file. */
	at: number;
}

const TITLES: Record<Section, string> = { intro: "About", experience: "Experience", projects: "Projects", volunteering: "Volunteering", education: "Education", writing: "Writing", skills: "Skills", languages: "Languages" };

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "2026-09" is "Sep 2026", "2026-09-30" is "30 Sep 2026". */
function when(date: string): string {
	const [year, month, day] = date.split("-");
	return [day && Number(day), MONTHS[Number(month) - 1], year].filter(Boolean).join(" ");
}

function span(start: string, end: string, open: string): string {
	if (!start) return end;
	if (!end && !open) return `since ${start}`;
	return start === end ? start : `${start} – ${end || open}`;
}

/** An address as people read it: without https:// and the slash at the end. */
const address = (url: string): Linked => ({ text: url.replace(/^https?:\/\/(www\.)?/, "").replace(/\/$/, ""), url });

/** On one line, without marks for the website and what can't be seen, however it was typed. */
const line = (text: string): string =>
	plainWords(text)
		.normalize("NFC")
		.replace(/[\u200b-\u200f\u202a-\u202e\u2060-\u2064\ufeff\u00ad\ufe0e\ufe0f]/g, "")
		.replace(/[\s\p{Cc}]+/gu, " ")
		.trim();

const plain = (...parts: (string | false | undefined)[]): Linked[] => parts.map((p) => line(p || "")).filter(Boolean).map((text) => ({ text }));

const paragraphs = (text: unknown): string[] => String(text ?? "").split(/\n+/).map(line).filter(Boolean);

function describe({ type, data }: Pick<Entry, "type" | "data">): Omit<CvEntry, "bullets"> {
	const d = data as Record<string, any>;
	switch (type) {
		case "job":
		case "volunteer":
			return {
				title: line(d.title || d.organization),
				dates: span(d.start ? when(d.start) : "", d.end ? when(d.end) : "", "present"),
				about: plain(d.title && d.organization, d.about, d.location, d.weeklyHours && `${d.weeklyHours} hours a week`),
				text: paragraphs(d.summary),
			};
		case "project":
			return { title: line(d.title), dates: d.status === "in_progress" ? "in progress" : "", about: [...plain(d.note), ...((d.links ?? []) as Link[]).map((l) => address(l.url))], text: paragraphs(d.summary) };
		case "education":
			return {
				title: line([d.degree, d.field].filter(Boolean).join(", ")),
				dates: span(d.start ? when(d.start) : "", d.end ? when(d.end) : "", ""),
				about: plain(d.school, d.location, d.certificate === "expected" && "certificate expected"),
				text: [...paragraphs(d.notes), ...(d.coursework?.length ? [line(`Coursework: ${d.coursework.join(", ")}`)] : [])],
			};
		case "writing":
			return { title: line(d.title), dates: d.date ? when(d.date) : "", about: d.link ? [address(d.link)] : [], text: [] };
	}
}

/** People type their own dash or dot in front. */
const bulletLine = (text: string) => line(text).replace(/^[-–•*]\s+/, "");

/** A level as people say it, with the exact one behind it. */
const SPOKEN: Record<string, string> = { native: "native", C2: "fluent, C2", C1: "fluent, C1", B2: "upper intermediate, B2", B1: "intermediate, B1", A2: "elementary, A2", A1: "beginner, A1" };

/** `at`: when the selection was made. */
export function cvContent(selection: Selection, source: Source, { email, website }: Reach, at: number): CvContent {
	const { basics } = source;
	const c = chosen(selection, source);
	const part = (name: Section, first: boolean): Part => {
		switch (name) {
			case "intro":
				return { of: name, title: first ? "" : TITLES.intro, paragraphs: paragraphs(c.intro) };
			case "skills":
				return { of: name, title: TITLES.skills, skills: c.skillGroups.map((g) => ({ name: line(g.name), items: g.items.map((s) => line(s.name)).join(", ") })) };
			case "languages":
				return { of: name, title: TITLES.languages, items: basics.languages.map((l) => `${line(l.language)} (${SPOKEN[l.level]})`) };
			default:
				return { of: name, title: TITLES[name], entries: c.entries.filter((e) => SECTION_OF[e.type] === name).map((e) => ({ ...describe(e), bullets: e.bullets.map((b) => bulletLine(b.text)) })) };
		}
	};
	const site = website ? [address(website)] : [];
	// Not the homepage beside a page of it.
	const links = basics.links.map((l) => address(l.url)).filter((l) => site[0]?.text !== l.text && !site[0]?.text.startsWith(`${l.text}/`));
	return {
		name: line(basics.name),
		headline: line(c.headline),
		contact: [
			...plain(basics.location),
			...(email ? [{ text: email, url: `mailto:${email}` }] : []),
			...(basics.phone ? [{ text: line(basics.phone), url: `tel:${basics.phone.replace(/[^\d+]/g, "")}` }] : []),
			...links,
			...site,
		],
		...(selection.photo && basics.photo && { photo: basics.photo }),
		parts: c.sections.map((name, i) => part(name, !i)),
		at,
	};
}
