// Writing down what was said.
import { base64, type AppEnv } from "./lib";
import { EARS, type Ear } from "./setups";

/** Whisper takes one second or six for the same recording, by chance: it gets it several times, at these moments, and the first answer counts. */
const TRIES_MS = [0, 0, 1500];
const MAX_MS = 12_000;
/** Less sure of the language than this, Whisper often takes a similar one: Persian for Arabic. */
const SURE_OF_LANGUAGE = 0.9;

/** The words of a recording (WAV); empty if nobody spoke. `languages`: the codes of those the user probably speaks. */
export function writeDown(env: AppEnv, ear: Ear, recording: ArrayBuffer, languages: string[]): Promise<string> {
	return within(MAX_MS, ear === "whisper" ? whisper(env, recording, languages) : nova(env, recording));
}

async function whisper(env: AppEnv, recording: ArrayBuffer, languages: string[]): Promise<string> {
	const audio = base64(recording);
	const write = async (language?: string) => {
		// Without the filter it hears "Thank you." in a silence.
		const { text, transcription_info: info } = await run<{ text?: string; transcription_info?: { language?: string; language_probability?: number } }>(env, EARS.whisper, { audio, vad_filter: true, condition_on_previous_text: false, ...(language && { language }) });
		return { text: (text ?? "").trim(), language: info?.language, sure: info?.language_probability ?? 1 };
	};
	const heard = await soonest(() => write());
	const other = languages.find((l) => l !== "en");
	if (!heard.text || !heard.language || !other || heard.sure >= SURE_OF_LANGUAGE || languages.includes(heard.language)) return heard.text;
	return (await soonest(() => write(other))).text;
}

async function nova(env: AppEnv, recording: ArrayBuffer): Promise<string> {
	const { results } = await run<{ results?: { channels?: { alternatives?: { transcript?: string }[] }[] } }>(env, EARS.nova, { audio: { body: new Response(recording).body, contentType: "audio/wav" }, detect_language: true, smart_format: true });
	return (results?.channels?.[0]?.alternatives?.[0]?.transcript ?? "").trim();
}

export const run = <T>(env: AppEnv, model: string, input: object) => env.AI.run(model as keyof AiModels, input as never) as Promise<T>;

export function within<T>(ms: number, work: Promise<T>): Promise<T> {
	return Promise.race([
		work,
		scheduler.wait(ms).then((): never => {
			throw new Error(`No answer from the model within ${ms / 1000} seconds`);
		}),
	]);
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
	).catch((e: unknown) => {
		throw e instanceof AggregateError ? e.errors[0] : e;
	});
}
