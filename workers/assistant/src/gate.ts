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
	const lines = before.map((l) => `${l.ago} s ago, ${l.who}${l.forIt === undefined ? "" : l.forIt ? `, to ${name}` : `, not to ${name}`}: ${l.text}`);
	const answer = run<{ answers: { for_it: { noul: number } } }>(env, model, {
		// Only Cloudflare's own want to be named again.
		...(model.startsWith("@cf/") && { model: model.split("/").pop() }),
		state: {
			situation: `${name} is a voice assistant that hears everything said around its owner, most of which is not for it.`,
			conversation_before: lines.length ? lines : "Nothing was said yet",
			just_said: now,
		},
		questions: {
			for_it: {
				type: "noul",
				instructions: [
					`Is \`just_said\` meant for ${name}, so that ${name} should react to it?`,
					`Yes: ${name} is spoken to by name (a machine wrote it down, so the name may be misspelled or in another alphabet); it asks or orders something an assistant can do and no person present is being asked; or it carries on what was said to ${name} shortly before, like a follow-up question, a correction or an answer.`,
					`No: people talk with each other, or on the phone; ${name} is only talked about; someone thinks aloud; it answers another person; or it comes from a video, the radio or a song.`,
					"The language doesn't matter. Use who speaks, how long ago the lines before were, and who they were for.",
				].join(" "),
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
