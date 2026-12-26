// What a sentence is: for Coco or not, whole or not, and which command. A small model that only ever chooses says how sure it is
// of each; from that follows what Coco does. It leaves to the text model what it isn't sure of.
import { run, within } from "./hear";
import { base64, type AppEnv } from "./lib";
import type { Turn } from "./think";

const MAX_MS = 6000;
const CUT_OFF = 0.8;
const MAX_BEFORE = 4;
const MAX_BEFORE_CHARS = 300;

/** What the user can want, as the decider is told. */
export const WANTS = {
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

/** What was said: written down, or as it sounded (WAV). */
export type Heard = { text: string } | { recording: ArrayBuffer };

export interface Moment {
	before: Turn[];
	/** Another app is in front, and Coco listens beside it. */
	away: boolean;
	apps: string[];
	/** What can be pressed on the screen, by number. */
	screen: Record<string, string>;
	/** From here on it counts as said to Coco. */
	forCoco: number;
	/** From here on Coco acts by itself. */
	sure: number;
}

export interface Decision {
	/**
	 * What Coco does, to compare with what it should: `ignore`, `unfinished` (waits for the rest), `think` (the text model takes
	 * over), or a command of {@link WANTS}, with what it is about: `open_app:Telegram`, `tap:3`.
	 */
	does: string;
	/** How sure the model was of each part, 0 to 1. */
	forCoco: number;
	cutOff: number;
	want: [string, number];
	app: [string, number];
	tap?: [string, number];
}

type Choice = { choice: string; confidence: number };

export async function decide(env: AppEnv, model: string, heard: Heard, { before, away, apps, screen, forCoco, sure }: Moment): Promise<Decision> {
	const sound = "recording" in heard;
	const it = sound ? "what is said in the audio clip" : "`heard`";
	const none = (what: string) => ({ none: what });
	const { answers: a } = await within(
		MAX_MS,
		run<{ answers: Record<string, any> }>(env, model, {
			// Only Cloudflare's own want to be named again.
			...(model.startsWith("@cf/") && { model: model.split("/").pop() }),
			state: {
				now: away ? "Another app is open, and Coco listens beside it" : "Coco is open and listens",
				said_before: before.slice(-MAX_BEFORE).map((t) => `${t.role === "user" ? "user" : "coco"}: ${t.text.slice(-MAX_BEFORE_CHARS)}`),
				...(Object.keys(screen).length && { screen }),
				...(!sound && { heard: heard.text }),
			},
			...(sound && { audio: [`data:audio/wav;base64,${base64(heard.recording)}`] }),
			questions: {
				to_coco: {
					type: "noul",
					instructions: `Did the user say ${it} to Coco, the assistant on their phone? Commands for a phone, questions an assistant can answer, and replies to what Coco said last are said to Coco. Talk with another person, a phone call, a video or the radio, thinking aloud and noise are not.`,
				},
				cut_off: { type: "noul", instructions: `Does ${it} break off in the middle of a sentence, so that the speaker is sure to go on?` },
				want: { type: "choice", instructions: `What does the user want from the phone with ${it}?${sound ? "" : " It was written down by a machine and may be misheard."}`, criteria: WANTS },
				app: {
					type: "choice",
					instructions: `Which app does the user name in ${it}? They may use another name for it, an old name or another alphabet.`,
					criteria: { ...Object.fromEntries(apps.map((name) => [name, name])), ...none("No app, or one that is not in this list") },
				},
				...(Object.keys(screen).length && { tap: { type: "choice", instructions: `The user looks at \`screen\`. Which element do they want pressed with ${it}?`, criteria: { ...screen, ...none("None of these, or it is not clear which one") } } }),
			},
		}),
	);
	const pick = ({ choice, confidence }: Choice): [string, number] => [choice, confidence];
	const d = { forCoco: a.to_coco.noul as number, cutOff: a.cut_off.noul as number, want: pick(a.want), app: pick(a.app), ...(a.tap && { tap: pick(a.tap) }) };
	return { does: does(d, forCoco, sure), ...d };
}

function does({ forCoco, cutOff, want: [want, wantSure], app: [app, appSure], tap }: Omit<Decision, "does">, enough: number, sure: number): string {
	if (forCoco < enough) return "ignore";
	if (cutOff >= CUT_OFF) return "unfinished";
	if (want === "other" || wantSure < sure) return "think";
	if (want === "open_app") return app !== "none" && appSure >= sure ? `open_app:${app}` : "think";
	if (want === "tap") return tap && tap[0] !== "none" && tap[1] >= sure ? `tap:${tap[0]}` : "think";
	return want;
}

/** Coco does something by itself. */
export const acts = (does: string) => !["ignore", "unfinished", "think"].includes(does);
