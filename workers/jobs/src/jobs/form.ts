// What the application form of a job asks for. The agent that finds the job reads the form and saves it with the job, so
// that the application answers what is really asked. docs/jobs/API.md "The form".
import { HttpError } from "../lib";
import { list, number, object, requiredText } from "../validation";

export interface FormField {
	/** In the words of the form. */
	question: string;
	required: boolean;
	/** What can be chosen; empty where one writes. */
	options: string[];
	/** The most characters it takes; null when it doesn't say. */
	max: number | null;
}

export const FORM_MEANS =
	'what the application form asks for: a list with every field of it in its order, [{ question (its label, word for word), required (true or false), options? (every choice, word for word), max? (the most characters it takes) }], also the plain ones like Email or Resume. Open the form for it: it is often behind an Apply button, on a page of its own. [] when one applies by mail; then the posting has the address and all it says about the mail. The word unknown when you can\'t see it, never a guess';

/** As it is stored. */
export function readForm(v: unknown, what: string): string | null {
	if (v === null) return null;
	if (typeof v === "string" && v.trim().toLowerCase() === "unknown") return "";
	if (typeof v === "string") throw new HttpError(400, `${what} is a list of the form's fields, or the word unknown`);
	return JSON.stringify(
		list(v, what, 100, (item, at): FormField => {
			const f = object(item, at, ["question", "required", "options", "max"]);
			if (f.required !== undefined && f.required !== null && typeof f.required !== "boolean") throw new HttpError(400, `${at}.required is true or false`);
			return {
				question: requiredText(f.question, `${at}.question`, 1000),
				required: f.required === true,
				options: list(f.options ?? [], `${at}.options`, 300, (o, w) => requiredText(o, w, 300)),
				max: f.max === undefined || f.max === null ? null : number(f.max, `${at}.max`, 1, 100_000, true),
			};
		}),
	);
}

/** Null when nobody saw it. */
export const formOf = (stored: string | null): FormField[] | null => (stored ? JSON.parse(stored) : null);

/** Labels of what every application has with it anyway: the details of the owner, the CV and the letter. */
const PLAIN = /^((your|legal|preferred|full|first|last|middle|given|family|sur|and|&|\/) ?)*name$|e-?mail|phone|mobile|r[eé]sum[eé]|\bcv\b|cover letter|linkedin|github|website|portfolio|photo/i;
/** Longer than this it is a question, whatever words are in it. */
const LABEL = 40;

/** What of it needs an answer of its own. */
export const questionsIn = (form: readonly FormField[]): FormField[] => form.filter((f) => f.question.length > LABEL || f.question.includes("?") || !PLAIN.test(f.question.replace(/[*:]|\((optional|required)\)/gi, "").trim()));

const flat = (question: string) => question.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();

/** The field of the form that this question is. */
export const fieldFor = (form: readonly FormField[], question: string): FormField | undefined => form.find((f) => flat(f.question) === flat(question));

/** Refuses an answer the form wouldn't take. */
export function checkAnswer({ options, max }: FormField, text: string, what: string): void {
	const picked = text.split("\n").map((t) => t.trim());
	if (options.length && !picked.every((t) => options.includes(t))) throw new HttpError(400, `${what}: the form lets one choose, so the text is one of these exactly (several: one in each line): ${options.join(" | ").slice(0, 2000)}`);
	// Some forms count a new line as two.
	const long = text.replace(/\n/g, "\r\n").length;
	if (max && long > max) throw new HttpError(400, `${what} has ${long} characters, and the form takes ${max}. Write it anew with at most ${Math.max(1, Math.floor(max / 8))} words`);
}
