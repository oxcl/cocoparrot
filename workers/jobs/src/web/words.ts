// What things are called on the pages. The Android app says it in the same words (ui/Format.kt, JobFormat.kt, ControlFormat.kt).
import { hostOf, isWebAddress, type Fact, type IconName, type Tone } from "@coco/web-ui/pages";
import type { Activity } from "../activity";
import type { Right } from "../caller";
import type { Research } from "../companies";
import type { Job, JobSummary } from "../jobs/view";
import type { Status } from "../jobs/status";
import type { Entry } from "../profile/entries";
import type { EntryType } from "../profile/entry-data";
import type { Section } from "../cv/selection";
import type { Material } from "../profile/material";
import type { SearchLists } from "../search";
import { FITS_PROFILE, payText, type Pay, type SavedSearch } from "../searches";
import type { Fields } from "../target";
import { bothDates, momentText, monthText, period, studied } from "./dates";

type Pair = readonly [string, string];
const labelOf = (pairs: readonly Pair[], id: string) => pairs.find(([p]) => p === id)?.[1] ?? id;

// ---------- Profile ----------

/** In the order they are shown: what one is called and the title of its list. */
export const ENTRY_TYPES: readonly { id: EntryType; one: string; many: string; icon: IconName; tone: Tone }[] = [
	{ id: "job", one: "Job", many: "Jobs", icon: "briefcase", tone: "blue" },
	{ id: "project", one: "Project", many: "Projects", icon: "code", tone: "green" },
	{ id: "volunteer", one: "Volunteering", many: "Volunteering", icon: "heart", tone: "red" },
	{ id: "education", one: "Education", many: "Education", icon: "school", tone: "yellow" },
	{ id: "writing", one: "Writing", many: "Writing", icon: "edit", tone: "neutral" },
];

/** The one switch of an entry. */
export const ON_CV = { label: "Can be on my CV", meaning: "Switched off, it never goes on a CV you send. An assistant still reads it, for example to fill in a form that asks for your full history." };

export const PROJECT_STATUSES: readonly Pair[] = [["idea", "Idea"], ["in_progress", "In progress"], ["shipped", "Shipped"]];
export const CERTIFICATES: readonly Pair[] = [["none", "None"], ["expected", "Expected"], ["received", "Received"]];
export const LINK_KINDS: readonly Pair[] = [["", "Not said"], ["source", "The code"], ["live", "The running thing"], ["other", "Something else"]];
/** The parts of a resume. */
export const SECTION_NAMES: Record<Section, string> = { intro: "Introduction", experience: "Experience", projects: "Projects", volunteering: "Volunteering", education: "Education", writing: "Writing", skills: "Skills", languages: "Languages" };
export const LEVELS: readonly Pair[] = [["A1", "A1"], ["A2", "A2"], ["B1", "B1"], ["B2", "B2"], ["C1", "C1"], ["C2", "C2"], ["native", "Native"]];

const given = (lines: (string | null | undefined | false)[]): string[] => lines.filter((l): l is string => !!l);

/** The facts of an entry below its title, each on a line of its own. */
export function entryFacts({ type, data }: Entry): string[] {
	const d = data as Record<string, any>;
	switch (type) {
		case "job":
		case "volunteer":
			return given([d.about, period(d.start, d.end), d.location, d.weeklyHours && `${d.weeklyHours} hours a week`]);
		case "project":
			return given([d.status && labelOf(PROJECT_STATUSES, d.status), d.note, d.tags?.join(", "), d.users && `Users: ${d.users}`]);
		case "education":
			return given([d.field, studied(d.start, d.end), d.location, d.certificate && `Certificate: ${labelOf(CERTIFICATES, d.certificate).toLowerCase()}`]);
		case "writing":
			return given([d.date && bothDates(d.date)]);
	}
}

/** The newest first, what has no end yet on top. */
export function newestFirst<T extends Entry>(entries: readonly T[]): T[] {
	const key = ({ data }: T) => {
		const d = data as Record<string, any>;
		return `${d.end ?? d.date ?? "9999"} ${d.start ?? ""}`;
	};
	return [...entries].sort((a, b) => key(b).localeCompare(key(a)) || b.createdAt - a.createdAt);
}

export const materialAuthor = (m: Material): string => (m.addedBy !== "owner" ? `Added by ${m.addedBy}` : "Written by you");
/** The beginning of a long text where only its choice matters. */
export const preview = (text: string, max = 280): string => (text.length <= max ? text : `${text.slice(0, max).trimEnd()}…`);
export const IN_GENERAL = "About you in general";

export const sizeText = (bytes: number): string => (bytes >= 1_000_000 ? `${(bytes / 1_000_000).toFixed(1)} MB` : bytes >= 1_000 ? `${Math.floor(bytes / 1_000)} KB` : `${bytes} bytes`);
export const count = (n: number, one: string, many = `${one}s`): string => `${n} ${n === 1 ? one : many}`;

// ---------- Jobs ----------

/** In the order a job goes through them, with what setting one means. */
export const JOB_STATUSES: readonly { id: Status; label: string; tone: Tone; meaning: string }[] = [
	{ id: "found", tone: "neutral", label: "Found", meaning: "It waits for a verdict or for you to decide." },
	{ id: "shortlisted", tone: "blue", label: "Shortlisted", meaning: "It fits. An agent researches the company, then writes the CV." },
	{ id: "preparing", tone: "yellow", label: "Preparing", meaning: "An agent writes the CV, without more research." },
	{ id: "ready", tone: "green", label: "Ready to submit", meaning: "Everything is written. Its CV must have nothing open." },
	{ id: "submitted", tone: "blue", label: "Submitted", meaning: "You sent the application. The CV and the answers are kept as they are now." },
	{ id: "interview", tone: "green", label: "Interview", meaning: "They want to talk to you." },
	{ id: "offer", tone: "green", label: "Offer", meaning: "They want you." },
	{ id: "rejected", tone: "red", label: "Rejected", meaning: "They said no." },
	{ id: "skipped", tone: "neutral", label: "Skipped", meaning: "You don't want it. Nothing more is done for it." },
	{ id: "closed", tone: "neutral", label: "Closed", meaning: "It is over, or the job is gone. Nothing more is done for it." },
];
/** How far a job is when only the owner works on it: the same statuses, fewer of them and in plain words. The app has the same (TrackerFormat.kt). */
const TRACKER_STATUSES: typeof JOB_STATUSES = [
	{ id: "found", tone: "neutral", label: "Saved", meaning: "You may apply for it." },
	{ id: "submitted", tone: "blue", label: "Applied", meaning: "You sent your application." },
	{ id: "interview", tone: "green", label: "Interview", meaning: "They want to talk to you." },
	{ id: "offer", tone: "green", label: "Offer", meaning: "They want you." },
	{ id: "rejected", tone: "red", label: "Rejected", meaning: "They said no." },
	{ id: "closed", tone: "neutral", label: "Closed", meaning: "It is over, or you don't want it any more." },
];
const trackerStatus = (id: Status): Status => (["shortlisted", "preparing", "ready"].includes(id) ? "found" : id === "skipped" ? "closed" : id);
/** The statuses to choose from. */
export const statusesFor = (assisted: boolean) => (assisted ? JOB_STATUSES : TRACKER_STATUSES);
/** A status as it is shown. */
export const statusFor = (assisted: boolean, id: Status) => statusesFor(assisted).find((s) => s.id === (assisted ? id : trackerStatus(id)))!;

export const statusTone = (id: Status): Tone => JOB_STATUSES.find((s) => s.id === id)!.tone;
export const statusName = (id: string): string => JOB_STATUSES.find((s) => s.id === id)?.label ?? id;

export const JOB_FILTERS = [["running", "Applications"], ["collected", "Collected"], ["skipped", "Skipped"], ["closed", "Closed"]] as const;
/** The lists to choose from. What was skipped while there was an assistant can still be found. */
export const filtersFor = (assisted: boolean, counts: Record<string, number>): readonly Pair[] =>
	assisted ? JOB_FILTERS : [["active", "Saved"], ["submitted", "Applied"], ...(counts.skipped ? [["skipped", "Skipped"] as const] : []), ["closed", "Closed"]];
/** The list that opens first. */
export const firstFilter = (assisted: boolean): string => (assisted ? "running" : "active");
/** The list a job is in. `begun`: there is a CV for it. */
export const filterOf = (assisted: boolean, { status, begun }: { status: Status; begun: boolean }): string => {
	if (status === "skipped") return "skipped";
	if (["rejected", "closed"].includes(status)) return "closed";
	const sent = ["submitted", "interview", "offer"].includes(status);
	if (!assisted) return sent ? "submitted" : "active";
	return sent || status === "ready" || (status === "preparing" && begun) ? "running" : "collected";
};

/** "Skip" is for jobs that weren't sent. */
export const canSkip = (j: Pick<JobSummary, "status">): boolean => ["found", "shortlisted", "preparing", "ready"].includes(j.status);
/** "Bring back" is for jobs that ended. */
export const canBringBack = (j: Pick<JobSummary, "status">): boolean => ["skipped", "rejected", "closed"].includes(j.status);

/** What a job is called, whatever is known about it. */
export const jobTitle = (j: { title: string; url: string | null; company?: string }): string => j.title || (j.company ? `A job at ${j.company}` : isWebAddress(j.url) ? `A job on ${hostOf(j.url)}` : "A job added as text");

const UNKNOWN = "unknown";
/** The word "unknown" as a sentence of its own. */
export const known = (what: string, value: string): string => (value === UNKNOWN ? `${what} unknown` : value);

export const VERDICTS: Record<NonNullable<JobSummary["verdict"]>, { label: string; tone: Tone; icon: IconName }> = {
	apply: { label: "Apply", tone: "green", icon: "check" },
	skip: { label: "Skip", tone: "red", icon: "close" },
};

/** By priority, the last first. */
const PRIORITY = ["Lowest", "Low", "Medium", "High", "Top"];
export const priorityName = (priority: number): string => `${PRIORITY[priority - 1]} priority`;

/** Why a job has its status. A reason that only repeats the verdict is left out. */
export const statusReason = (j: JobSummary): string => (j.statusReason !== j.verdictLine ? j.statusReason : "");

/** Everything known about a job besides its title and company, with what it is called. */
export const jobFacts = (j: Job): Fact[] =>
	(
		[
			["Location", j.location, "place"],
			["Salary", j.salary, "money"],
			["Language", j.language, "speech"],
			["Visa", j.visa, "id"],
			["Posted", j.postedOn && bothDates(j.postedOn), "calendar"],
			["Apply until", j.deadline && bothDates(j.deadline), "hourglass"],
		] as const
	).flatMap(([label, text, icon]) => (text ? [{ label, value: text === UNKNOWN ? "Unknown" : text, icon }] : []));

/** What was found out about the company. What nobody could find out is said too. */
export const researchParts = (r: Research): Fact[] =>
	(
		[
			["What they make", r.product],
			["Technology", r.stack],
			["News", r.news],
			["Money", r.funding],
			["Blog", r.blog],
			["GitHub", r.github],
		] as const
	).flatMap(([label, text]) => (text ? [{ label, value: text === UNKNOWN ? "Unknown" : text }] : []));

/** Who did something, as history names them. */
export const byWhom = (actor: string): string => (actor === "owner" ? "You" : actor === "system" ? "Coco Jobs itself" : actor);

// ---------- Control ----------

export const ACTIVITY_FILTERS: readonly Pair[] = [["all", "All"], ["runs", "Runs"], ["found", "Found"], ["skipped", "Skipped"], ["emails", "Emails"], ["errors", "Errors"]];

export const SEARCH_LISTS = [
	{ id: "companies", label: "Companies to watch", hint: "Their own career pages are looked at too." },
	{ id: "sources", label: "Where to look", hint: "Job boards, newsletters and other places the agents shouldn't miss." },
	{ id: "avoid", label: "Avoid", hint: "Companies, industries or anything else you never want, whatever the search." },
] as const satisfies readonly { id: keyof SearchLists; label: string; hint: string }[];

export const WORKPLACES: readonly { id: SavedSearch["workplace"]; label: string }[] = [
	{ id: "any", label: "Remote or on site" },
	{ id: "remote", label: "Only remote" },
	{ id: "on_site", label: "Only on site" },
];
/** Offered to choose from; anything else can be typed. The app offers the same (SearchFormat.kt). */
export const KIND_IDEAS = [FITS_PROFILE, "IT", "Software developer", "Web developer", "Android developer", "DevOps", "System administrator", "Data", "IT support"];
export const COUNTRY_IDEAS = ["Germany", "Netherlands", "Austria", "Switzerland", "Belgium", "France", "Spain", "Sweden", "Denmark", "Norway", "Finland", "Ireland", "United Kingdom", "Poland", "Canada", "United States"];
export const LANGUAGE_IDEAS = ["English", "German", "Dutch", "French"];

export const RIGHTS: readonly { id: Right; label: string; meaning: string }[] = [
	{ id: "search", label: "Find jobs", meaning: "Looks for jobs that fit your searches and saves them." },
	{ id: "work", label: "Do the work", meaning: "Asks what is next and does it: judges the jobs, researches the companies, prepares the applications and drafts messages to people there. You write the final text." },
	{ id: "manage", label: "Manage", meaning: "Changes what you can: jobs, their status, the search, your profile. Never your own words, never “submitted”. Includes finding jobs." },
];
const rightName = (id: string): string => RIGHTS.find((r) => r.id === id)?.label ?? id;

/** How a phone is notified (docs/SHARED.md §5), and what that means. */
const TRANSPORTS: Record<string, { label: string; meaning: string; tone: Tone }> = {
	unified: { label: "Through Coco Cloud", meaning: "Another app on the phone, such as Coco Cloud, receives for all apps.", tone: "green" },
	socket: { label: "Always connected", meaning: "The app stays connected and shows notifications itself.", tone: "green" },
	none: { label: "No notifications", meaning: "The app asks for news when it is opened.", tone: "neutral" },
};
export const transportWords = (id: string) => TRANSPORTS[id] ?? { label: id, meaning: "", tone: "neutral" as const };

// ---------- What a change changed ----------

const FIELD_NAMES: Record<string, string> = {
	statusReason: "Reason",
	submittedAt: "Submitted",
	postedOn: "Posted",
	deadline: "Apply until",
	url: "Web address",
	posting: "Text of the ad",
	entryId: "About",
	onCv: ON_CV.label,
	author: "Whose words",
	weeklyHours: "Hours a week",
	intros: "Introductions",
	users: "Who uses it",
	reference: "Who can be asked",
	about: "What the organization is",
	headline: "Title",
	introId: "Introduction",
	skillGroups: "Skills",
	path: "Page on your website",
	sections: "Order",
	entries: "What is on it",
	websiteUrl: "Website",
	mailDomain: "Domain of the addresses",
	guideText: "Your words for agents",
	...Object.fromEntries(SEARCH_LISTS.map((f) => [f.id, f.label])),
	kinds: "Kind of work",
	pay: "Pay at least",
	sponsor: "The employer sponsors a visa",
	enabled: "Switched on",
};
const fieldName = (name: string): string => FIELD_NAMES[name] ?? name.charAt(0).toUpperCase() + name.slice(1).replace(/[A-Z]/g, (c) => ` ${c.toLowerCase()}`);

const EMPTY = "Empty";
const AUTHORS: readonly Pair[] = [["owner", "Yours"], ["ai", "Drafted by AI"], ["basics", "From Basics"]];

/** The value of a field in words. */
function fieldText(name: string, value: unknown, zone: string, entryName: (id: string) => string | undefined): string {
	if (value === null || value === undefined || value === "") return name === "end" ? "Now" : name === "entryId" ? IN_GENERAL : EMPTY;
	if (typeof value === "boolean") return value ? "Yes" : "No";
	if (name === "pay") return payText(value as Pay);
	if (name === "introId") return "Another introduction";
	if (name === "sections") return (value as Section[]).map((s) => SECTION_NAMES[s]).join(", ");
	if (name === "entries") return (value as { id: string; title?: string; bullets: string[] }[]).map((e) => `${e.title ?? entryName(e.id) ?? "An entry"}: ${count(e.bullets.length, "bullet")}`).join("\n") || EMPTY;
	// The profile names its skills, a resume only says which.
	if (name === "skillGroups") {
		const groups = value as { name?: string; items: (string | { name: string })[] }[];
		return groups.map((g) => [g.name, g.items.every((i) => typeof i === "string") ? count(g.items.length, "skill") : g.items.map((i) => (i as { name: string }).name).join(", ")].filter(Boolean).join(": ")).join("\n") || EMPTY;
	}
	if (Array.isArray(value)) return value.map((v) => (name === "rights" ? rightName(String(v)) : fieldText("", v, zone, entryName))).join("\n") || EMPTY;
	// A link or an introduction: its texts, without the id.
	if (typeof value === "object") return Object.entries(value).flatMap(([k, v]) => (k !== "id" && v ? [String(v)] : [])).join("\n") || EMPTY;
	const text = String(value);
	switch (name) {
		case "submittedAt":
			return momentText(Number(value), zone);
		case "status":
			return labelOf(PROJECT_STATUSES, statusName(text));
		case "author":
			return labelOf(AUTHORS, text);
		case "workplace":
			return WORKPLACES.find((w) => w.id === text)?.label ?? text;
		case "level":
			return labelOf(LEVELS, text);
		case "certificate":
			return labelOf(CERTIFICATES, text);
		case "entryId":
			return entryName(text) ?? "An entry";
		case "postedOn":
		case "deadline":
		case "date":
			return bothDates(text);
		case "start":
		case "end":
			return monthText(text);
		default:
			return text;
	}
}

/** `before` is null for what was added, `after` for what was deleted. */
interface FieldChange {
	label: string;
	before: string | null;
	after: string | null;
}

/** What a row of the history changed, field by field. Adding and deleting say so in the summary; here is what the thing holds. */
export function fieldChanges(row: Activity, zone: string, entryName: (id: string) => string | undefined): FieldChange[] {
	const [before, after] = [row.before ?? {}, row.after ?? {}];
	return [...new Set([...Object.keys(before), ...Object.keys(after)])]
		.filter((name) => name !== "deleted")
		.map((name): FieldChange => {
			const label = fieldName(name);
			// History keeps only which text it was, not the text.
			if (name === "posting") return { label, before: (before as Fields).posting ? "The text before" : null, after: (after as Fields).posting ? "Another text" : null };
			const holds = (fields: object, other: object) => {
				const text = name in fields ? fieldText(name, (fields as Record<string, unknown>)[name], zone, entryName) : null;
				return text === EMPTY && !(name in other) ? null : text;
			};
			return { label, before: holds(before, after), after: holds(after, before) };
		})
		.filter((f) => f.before !== f.after);
}
