// Whether what was just said is meant for the assistant. A small model that only ever answers how sure it is, so that nothing bigger runs
// for talk that isn't. It sees the conversation: "and tomorrow?" alone tells nothing.
import { run } from "./hear";
import type { AppEnv } from "./lib";

export const GATES = [
	{ id: "@cf/cloudflare/clef-2", name: "Clef 2" },
	{ id: "typesafe/jev", name: "Jev (needs credits on Cloudflare's AI Gateway)" },
];
const MAX_MS = 6000;

export interface Line {
	who: string;
	text: string;
	/** Seconds ago. */
	ago: number;
	/** Whether it was for the assistant; undefined while nobody knows. */
	forIt?: boolean;
}

/** From 0, surely not for the assistant, to 1. `before`: oldest first. */
export async function isForIt(env: AppEnv, model: string, name: string, before: Line[], now: string[]): Promise<number> {
	const lines = before.map((l) => `${l.ago} s ago, ${l.who}${l.forIt === undefined ? "" : l.forIt ? ", to you" : ", not to you"}: ${l.text}`);
	const answer = run<{ answers: { for_it: { noul: number } } }>(env, model, {
		// Only Cloudflare's own want to be named again.
		...(model.startsWith("@cf/") && { model: model.split("/").pop() }),
		state: {
			you: `You are ${name}, a voice assistant. You hear everything said around your owner.`,
			conversation_before: lines.length ? lines : "Nothing was said yet",
			just_said: now,
		},
		questions: {
			for_it: {
				type: "noul",
				instructions: `Is your owner talking to you in \`just_said\`? Your name, ${name}, may be misspelled. Without your name, judge from the conversation: a follow-up to something said to you is for you, talk with other people is not.`,
			},
		},
	});
	const { answers } = await Promise.race([
		answer,
		scheduler.wait(MAX_MS).then((): never => {
			throw new Error(`No answer within ${MAX_MS / 1000} seconds`);
		}),
	]);
	return answers.for_it.noul;
}
