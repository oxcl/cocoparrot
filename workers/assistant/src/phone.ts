// What Coco can do with the phone itself. The phone does it (Phone.kt) when the stream of /call or /ask says so.
// Short, common commands are recognised here from the words alone, without waiting for a model. The phone recognises the same
// by itself, sooner (Commands.kt), and doesn't do them twice.
import type { Offered } from "./apps";

export type Action =
	| { type: "flashlight"; on: boolean }
	| { type: "toggle_flashlight" }
	/** Ends the conversation. */
	| { type: "close" }
	| { type: "camera"; mode: "photo" | "selfie" | "video" }
	/** `exact`: only an app with exactly this name. */
	| { type: "open_app"; name: string; exact: boolean }
	| { type: "timer"; seconds: number; label: string }
	| { type: "alarm"; hour: number; minute: number; label: string }
	| { type: "volume"; percent: number };

/** What the phone says came of it, for the model. */
export interface Outcome {
	ok: boolean;
	text: string;
}

const any = (...words: string[]) => `(?:${words.join("|")})`;
const LIGHT = `(?:(?:the|my|your) )?(?:phone s |phone )?${any("flashlight", "flash light", "torch", "flash")}`;
const LIGHT_FA = `${any("چراغ ?قوه", "چراغ", "فلش", "نور")}(?: ی)?(?: ${any("گوشی", "موبایل")})?(?: ${any("رو", "را", "و")})?`;
const DO_FA = any("کن", "کنید", "بکن", "کنین");
const CAMERA = "(?:(?:the|my|your) )?(?:phone s |phone )?camera(?: app)?";
const whole = (...patterns: string[]) => new RegExp(`^${any(...patterns)}$`);

const lights = (on: string, verbs: string, fa: string) => whole(`(?:turn|switch|put) ${on} ${LIGHT}`, `(?:turn|switch|put) ${LIGHT} ${on}`, `${LIGHT} ${on}`, `${verbs} ${LIGHT}`, `${LIGHT_FA} ${fa}(?: ${DO_FA})?`, `${fa} ${DO_FA} ${LIGHT_FA}`);

/** Clear before the sentence has ended. */
const AT_ONCE: [RegExp, Action][] = [
	[lights("on", any("enable", "activate"), "روشن"), { type: "flashlight", on: true }],
	[lights("off", any("disable", "deactivate"), "خاموش"), { type: "flashlight", on: false }],
	[whole("(?:open|start) (?:(?:the|my) )?(?:front|selfie) camera", "take a selfie", "دوربین (?:سلفی|جلو)(?: (?:رو|را|و))? باز ?کن", "(?:یه |یک )?سلفی (?:بگیر|بنداز)"), { type: "camera", mode: "selfie" }],
	[whole("(?:open|start) (?:(?:the|my) )?video camera", "(?:record|take|film) a video", "(?:یه |یک )?(?:فیلم|ویدیو) بگیر"), { type: "camera", mode: "video" }],
	[whole(`(?:open|start|launch) (?:up )?${CAMERA}`, "take a (?:photo|picture|pic)", "دوربین(?: (?:رو|را|و))? (?:باز ?کن|روشن کن|بیار)", "(?:یه |یک )?عکس (?:بگیر|بنداز)"), { type: "camera", mode: "photo" }],
];
/** Clear only when nothing follows: "flashlight" may go on with "off". */
const FINISHED: [RegExp, Action][] = [
	[whole(`(?:toggle )?${LIGHT}`, "چراغ ?قوه", "فلش"), { type: "toggle_flashlight" }],
	[whole("camera", "دوربین"), { type: "camera", mode: "photo" }],
	[
		whole(
			`(?:${any("ok", "okay", "alright", "all right")} )?(?:${any("bye", "bye bye", "goodbye", "good bye", "close", "close it", "close yourself", "you can close", "that s it", "that s all", "that is all", "that will be all", "i m done", "we re done", "see you")})(?: for (?:now|today))?`,
			`(?:${any("باشه", "خب", "اوکی", "مرسی")} )?${any("خداحافظ", "خدافظ", "بای", "بای بای", "ببند", "بسته شو", "بسه", "کافیه", "همین بود", "همین", "فعلا")}`,
		),
		{ type: "close" },
	],
];
const OPEN = [/^(?:open|launch)(?: up)? (?:(?:the|my) )?(.{2,30}?)(?: app)?$/, /^(?:برنامه (?:ی )?)?(.{2,30}?)(?: (?:رو|را|و))? باز ?کن$/];

export const plain = (text: string) =>
	text
		.toLowerCase()
		.replaceAll("ي", "ی")
		.replaceAll("ك", "ک")
		.replace(/[^\p{L}\p{M}\p{N}]+/gu, " ")
		.trim()
		.replace(/^(?:(?:hey|hi|ok|okay) )?(?:coco|koko|کوکو) /, "")
		.replace(/^(?:please|لطفا) /, "")
		.replace(/^(?:can|could|would|will) you (?:please )?/, "")
		.replace(/(?: (?:please|for me|(?<!for )now|thanks|thank you|coco|لطفا|برام))+$/, "");

/** The command that a text is, if it is nothing else: "don't turn on the flashlight" isn't one. Opening an app by its name needs the `finished` sentence. */
export function quickAction(text: string, finished: boolean): Action | undefined {
	const said = plain(text);
	const found = AT_ONCE.find(([pattern]) => pattern.test(said))?.[1];
	if (found || !finished) return found;
	const short = FINISHED.find(([pattern]) => pattern.test(said))?.[1];
	if (short) return short;
	const name = OPEN.map((p) => p.exec(said)?.[1]).find(Boolean);
	return name ? { type: "open_app", name, exact: true } : undefined;
}

const text = (v: unknown) => (typeof v === "string" ? v.trim().slice(0, 100) : "");
const whichIs = (v: unknown, min: number, max: number) => {
	if (!Number.isInteger(v) || (v as number) < min || (v as number) > max) throw new Error(`Give a whole number from ${min} to ${max}`);
	return v as number;
};
const number = { type: "integer" };
const string = { type: "string" };

/** A sentence with this is learned by the phone, which from then on does it by itself. */
const always = {
	type: "boolean",
	description:
		"true if the user's sentence means exactly this one action whenever they say it, whatever was said before and whatever the day or place. True for \"open insta\" or \"some light please\"; false for \"open it\", \"a bit louder\", \"yes\", or if you had to guess",
};

const TOOLS: Record<string, { description: string; properties: Record<string, object>; required: string[]; action: (a: any) => Action }> = {
	flashlight: { description: "Turns the flashlight on or off.", properties: { on: { type: "boolean" } }, required: ["on"], action: (a) => ({ type: "flashlight", on: a.on === true }) },
	camera: {
		description: "Opens the camera, which ends this conversation. The user presses the shutter.",
		properties: { mode: { type: "string", enum: ["photo", "selfie", "video"] } },
		required: ["mode"],
		action: (a) => ({ type: "camera", mode: a.mode === "selfie" || a.mode === "video" ? a.mode : "photo" }),
	},
	open_app: {
		description: "Opens an app, which ends this conversation.",
		properties: { name: { ...string, description: "As it is written under its icon, mostly in Latin letters, e.g. Instagram" } },
		required: ["name"],
		action: (a) => {
			if (!text(a.name)) throw new Error("name is missing");
			return { type: "open_app", name: text(a.name), exact: false };
		},
	},
	close: { description: "Ends this conversation and closes Coco. For when the user says goodbye or has finished; don't answer then.", properties: {}, required: [], action: () => ({ type: "close" }) },
	set_timer: { description: "Starts a timer. To remind the user of something, use the calendar instead if you have it.", properties: { seconds: number, label: string }, required: ["seconds"], action: (a) => ({ type: "timer", seconds: whichIs(a.seconds, 1, 86_400), label: text(a.label) }) },
	set_alarm: {
		description: "Sets an alarm for the next time it is this late, within 24 hours. To remind the user of something, use the calendar instead if you have it.",
		properties: { hour: { ...number, description: "0 to 23" }, minute: number, label: string },
		required: ["hour", "minute"],
		action: (a) => ({ type: "alarm", hour: whichIs(a.hour, 0, 23), minute: whichIs(a.minute, 0, 59), label: text(a.label) }),
	},
	set_volume: { description: "Sets how loud music and videos are.", properties: { percent: number }, required: ["percent"], action: (a) => ({ type: "volume", percent: whichIs(a.percent, 0, 100) }) },
};

/** Heard wrongly too easily to be learned: they have numbers in them. */
const NOT_LEARNED = ["set_timer", "set_alarm"];

/** The phone as one more app of the text model, but for the actions `without`. */
export const phoneTools = (act: (action: Action, always: boolean) => Promise<Outcome>, without: string[] = []): Offered => ({
	about: "The user's phone (tools phone__…). What the conversation says the phone has already done isn't to be done again.",
	tools: Object.entries(TOOLS).filter(([name]) => !without.includes(name)).map(([name, { description, properties, required, action }]) => ({
		name: `phone__${name}`,
		description,
		parameters: { type: "object", properties: NOT_LEARNED.includes(name) ? properties : { ...properties, always }, required: NOT_LEARNED.includes(name) ? required : [...required, "always"], additionalProperties: false },
		call: async (args) => {
			const { ok, text } = await act(action(args), (args as { always?: unknown }).always === true && !NOT_LEARNED.includes(name));
			return ok ? text : `Failed: ${text}`;
		},
	})),
});
