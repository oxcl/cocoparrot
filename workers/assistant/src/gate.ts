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
			situation: `${name} is a voice assistant on its owner's phone. It hears everything said around the owner, and most of that is not for it. Only the owner commands it; what other people say is there to understand the conversation.`,
			conversation_before: lines.length ? lines : "Nothing was said yet",
			just_said: now,
		},
		questions: {
			for_it: {
				type: "noul",
				instructions: [
					`Is \`just_said\` meant for ${name}, so that ${name} should react to it?`,
					`Yes if ${name} is called by name. A machine wrote this down and often mishears the name, also in another alphabet: a word that sounds a little like "${name}", or a name or title that fits nobody there, right before a command or a question is ${name}.`,
					`Yes if it carries on what was said to ${name} shortly before: a follow-up question, a correction, an answer, or asking whether ${name} has done it, even if others spoke in between.`,
					`Yes if it is a command for a phone or a question for an assistant, and nobody else has been talking lately, or the same was just said and nobody reacted.`,
					`No if the owner is in a conversation with others and it fits into that, even if it could be a command: without the name it is probably meant for them.`,
					`No if ${name} is only talked about, if it is thinking aloud or on a phone call, or a short word like "yes" or "aha" that answers another person.`,
					"The language doesn't matter.",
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
