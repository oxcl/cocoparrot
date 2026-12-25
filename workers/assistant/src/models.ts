// The two small models behind the voice, on Workers AI: one writes down what was said, one decides about it. Which ones is
// set in wrangler.jsonc (TRANSCRIBER, DECIDER); the text model that thinks is AGENT_MODEL (src/agent.ts).
import type { AppEnv } from "./lib";
import { base64 } from "./report";

/** The same recording takes the transcriber one second or six, by chance: it gets it several times, at these moments, and the first answer counts. */
const TRIES_MS = [0, 0, 1500];
const TRANSCRIBE_MS = 12_000;
const DECIDE_MS = 4000;
/** Less sure of the language than this, it is often a similar one: Persian taken for Arabic. */
const SURE_OF_LANGUAGE = 0.9;

export type Question =
	/** One of these. */
	| { type: "choice"; instructions: string; criteria: Record<string, string> }
	/** Yes or no. */
	| { type: "noul"; instructions: string; criteria?: { true: string; false: string } };
export type Answer = { choice: string; confidence: number };

/** Writes down a recording (WAV); empty if nobody spoke. `languages`: the codes of those the user probably speaks. */
export async function transcribe(env: AppEnv, recording: ArrayBuffer, languages: string[]): Promise<string> {
	const audio = base64(recording);
	const write = async (language?: string) => {
		// Without the filter it hears "Thank you." in a silence.
		const { text, transcription_info: info } = await run<{ text?: string; transcription_info?: { language?: string; language_probability?: number } }>(env, env.TRANSCRIBER, { audio, vad_filter: true, condition_on_previous_text: false, ...(language && { language }) });
		return { text: (text ?? "").trim(), language: info?.language, sure: info?.language_probability ?? 1 };
	};
	return within(TRANSCRIBE_MS, async () => {
		const heard = await soonest(() => write());
		const other = languages.find((l) => l !== "en");
		if (!heard.text || !heard.language || !other || heard.sure >= SURE_OF_LANGUAGE || languages.includes(heard.language)) return heard.text;
		return (await soonest(() => write(other))).text;
	});
}

/** Answers questions about a `state`: a choice with how sure it is (0 to 1), a yes-or-no question with how likely the yes is. */
export async function decide<Q extends Record<string, Question>>(env: AppEnv, state: object, questions: Q): Promise<{ [K in keyof Q]: Q[K] extends { type: "choice" } ? Answer : number }> {
	const { answers } = await within(DECIDE_MS, () => run<{ answers: Record<string, any> }>(env, env.DECIDER, { model: env.DECIDER.split("/").pop(), state, questions }));
	return Object.fromEntries(Object.entries(questions).map(([id, { type }]) => [id, type === "choice" ? { choice: answers[id].choice, confidence: answers[id].confidence } : answers[id].noul])) as any;
}

const run = <T>(env: AppEnv, model: string, input: object) => env.AI.run(model as keyof AiModels, input as never) as Promise<T>;

function within<T>(ms: number, work: () => Promise<T>): Promise<T> {
	return Promise.race([work(), scheduler.wait(ms).then((): never => {
		throw new Error(`No answer from the model within ${ms} ms`);
	})]);
}

/** The soonest answer of several tries. */
function soonest<T>(work: () => Promise<T>): Promise<T> {
	let done = false;
	return Promise.any(
		TRIES_MS.map(async (ms) => {
			if (ms) await scheduler.wait(ms);
			if (done) throw new Error("Not needed any more");
			const answer = await work();
			done = true;
			return answer;
		}),
	);
}
