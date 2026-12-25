// What to do about a sentence, before the text model has to think: words that are plainly a command (src/phone.ts), and else a
// small model that only ever chooses. It acts by itself where it is sure; the text model gets the rest.
import type { Turn } from "./history";
import type { AppEnv } from "./lib";
import { decide, type Answer, type Question } from "./models";
import type { Action } from "./phone";

/** Coco's card is in front of the user, who opened it to talk with it. Beside another app most of what is said is for others. */
const FOR_COCO = { card: 0.3, away: 0.45 };
const SURE = 0.7;
/** From here on the phone does it by itself the next time. */
const SURE_FOR_GOOD = 0.9;
const CUT_OFF = 0.8;
/** For pressing something, where a wrong one does more harm than the wait for the text model. */
const SURE_TO_TAP = 0.8;
const MAX_BEFORE = 4;
const MAX_BEFORE_CHARS = 300;
const MAX_LABEL_CHARS = 120;
const MAX_SCREEN_CHARS = 6000;

const WHAT = {
	open_app: "Open one app, and nothing else",
	flashlight_on: "Turn the flashlight on",
	flashlight_off: "Turn the flashlight off",
	camera: "Open the camera or take a photo",
	selfie: "Take a selfie",
	video: "Record a video",
	home: "Close or leave the app that is open, or go to the home screen",
	back: "Go back one screen",
	scroll_down: "Scroll down, show more",
	scroll_up: "Scroll up",
	tap: "Press, open or choose one single thing that is on the screen now, and nothing else",
	goodbye: "Goodbye, or that is all: end the conversation with Coco",
	stop: "Stop what Coco is doing or saying",
	other: "Anything else: a question, talk, a message or an alarm, or something that takes several steps",
};
type What = keyof typeof WHAT;

const ACTIONS: Partial<Record<What, Action>> = {
	flashlight_on: { type: "flashlight", on: true },
	flashlight_off: { type: "flashlight", on: false },
	camera: { type: "camera", mode: "photo" },
	selfie: { type: "camera", mode: "selfie" },
	video: { type: "camera", mode: "video" },
	home: { type: "key", key: "home" },
	back: { type: "key", key: "back" },
	scroll_down: { type: "scroll", direction: "down" },
	scroll_up: { type: "scroll", direction: "up" },
	goodbye: { type: "close" },
};
/** Mean the same whenever they are said. */
const LEARNED: What[] = ["open_app", "flashlight_on", "flashlight_off", "camera", "selfie", "video"];

/** What the phone knows about the moment. */
export interface Moment {
	/** What was said just before. */
	before: Turn[];
	/** Another app is in front, and Coco only a small bar beside it. */
	away: boolean;
	/** The names of the apps on the phone. */
	apps: string[];
	/** The phone has recognised a command in this sentence by itself, and done it. */
	did: boolean;
}

export type Verdict =
	/** Said to someone else. */
	| { type: "ignore" }
	/** The user goes on after a pause. */
	| { type: "unfinished" }
	| { type: "stop" }
	/** By the phone itself. */
	| { type: "done" }
	/** `learn`: the phone may do it by itself from now on. */
	| { type: "act"; action: Action; learn: boolean }
	/** Something on the screen is to be pressed, which has to be read first. */
	| { type: "tap" }
	/** For the text model. */
	| { type: "think" };

/** What to do about what was `heard`, and what the model `said` to that, for the history. */
export async function judge(env: AppEnv, heard: string, { before, away, apps, did }: Moment): Promise<{ verdict: Verdict; said: string }> {
	const last = before.slice(-MAX_BEFORE);
	const a = await decide(
		env,
		{ now: away ? "Another app is open, and Coco listens beside it" : "Coco is open and listens", said_before: last.map((t) => `${t.role === "user" ? "user" : "coco"}: ${t.text.slice(-MAX_BEFORE_CHARS)}`), heard },
		{
			to_coco: {
				type: "noul",
				instructions: "Did the user say `heard` to Coco, the assistant on their phone? Commands for a phone, questions an assistant can answer, and replies to what Coco said last are said to Coco. Talk with another person, a phone call, a video or the radio, and thinking aloud are not.",
			},
			cut_off: { type: "noul", instructions: "Does `heard` break off in the middle of a sentence, so that the speaker is sure to go on?" },
			what: { type: "choice", instructions: "What does the user want from the phone with `heard`? It was written down by a machine and may be misheard.", criteria: WHAT },
			app: { type: "choice", instructions: "Which app does the user name in `heard`? They may use another name for it, an old name or another alphabet.", criteria: { ...Object.fromEntries(apps.map((name) => [name, name])), none: "No app, or one that is not in this list" } },
		} satisfies Record<string, Question>,
	);
	const what = a.what.choice as What;
	const said = `for Coco ${percent(a.to_coco)}, cut off ${percent(a.cut_off)}, ${what} ${percent(a.what.confidence)}, app ${a.app.choice} ${percent(a.app.confidence)}`;
	const asked = last.at(-1)?.role === "assistant" && /[?؟]\s*$/.test(last.at(-1)!.text);
	return { verdict: verdict(), said };

	function verdict(): Verdict {
		// Badly heard, it isn't clear what it was; more was wanted only if that is.
		if (did && (what !== "other" || a.what.confidence < SURE)) return { type: "done" };
		if (a.to_coco < (away ? FOR_COCO.away : FOR_COCO.card)) return { type: "ignore" };
		if (a.cut_off >= CUT_OFF) return { type: "unfinished" };
		if (a.what.confidence < SURE) return { type: "think" };
		if (what === "stop") return { type: "stop" };
		// "The second one" answers Coco's question, and is nothing on the screen.
		if (what === "tap") return { type: asked ? "think" : "tap" };
		const learn = LEARNED.includes(what) && a.what.confidence >= SURE_FOR_GOOD;
		if (what === "open_app") return a.app.choice !== "none" && a.app.confidence >= SURE ? { type: "act", action: { type: "open_app", name: a.app.choice, exact: true }, learn: learn && a.app.confidence >= SURE_FOR_GOOD } : { type: "think" };
		const action = ACTIONS[what];
		return action ? { type: "act", action, learn } : { type: "think" };
	}
}

/** Which element of a `screen`, as the phone reads it (Reading.kt), the user means. Undefined if none is clearly the one. */
export async function elementFor(env: AppEnv, heard: string, screen: string): Promise<{ element?: number; said: string }> {
	const lines = screen.split("\n").map((line) => /^\[(\d+)\] (?!list\b)(.*".*)$/.exec(line)).filter((m) => m !== null);
	if (!lines.length) return { said: "nothing to press" };
	const { tap }: { tap: Answer } = await decide(
		env,
		{ screen: screen.slice(0, MAX_SCREEN_CHARS), heard },
		{ tap: { type: "choice", instructions: "The user looks at `screen` and says `heard`. Which element do they want pressed?", criteria: { ...Object.fromEntries(lines.map(([, number, what]) => [number, what!.slice(0, MAX_LABEL_CHARS)])), none: "None of these, or it is not clear which one" } } },
	);
	return { element: tap.choice !== "none" && tap.confidence >= SURE_TO_TAP ? Number(tap.choice) : undefined, said: `element ${tap.choice} ${percent(tap.confidence)}` };
}

const percent = (share: number) => `${Math.round(share * 100)}%`;
