// The models that write down what was said: two on Workers AI, and those of OpenRouter on the user's own key.
import { base64, type AppEnv } from "./lib";

export interface Model {
	id: string;
	name: string;
	/** Runs on OpenRouter, so it needs the user's key. */
	openRouter: boolean;
}

const WHISPER = "@cf/openai/whisper-large-v3-turbo";
const NOVA = "@cf/deepgram/nova-3";
const CLOUDFLARE: Model[] = [
	{ id: WHISPER, name: "Whisper Large v3 Turbo", openRouter: false },
	{ id: NOVA, name: "Deepgram Nova 3", openRouter: false },
];
const OPENROUTER = "https://openrouter.ai/api/v1";
const MAX_MS = 20_000;

/** All there are. OpenRouter's come from its own list, so a new one is there by itself; only Cloudflare's if it doesn't answer. */
export async function allModels(): Promise<Model[]> {
	try {
		const r = await fetch(`${OPENROUTER}/audio/transcriptions/models`, { cf: { cacheTtl: 3600, cacheEverything: true }, signal: AbortSignal.timeout(5000) });
		if (!r.ok) throw new Error(`HTTP ${r.status}`);
		const { data } = await r.json<{ data: { id: string; name: string }[] }>();
		return [...CLOUDFLARE, ...data.map(({ id, name }) => ({ id, name, openRouter: true })).sort((a, b) => a.name.localeCompare(b.name))];
	} catch (e) {
		console.error("OpenRouter's models", e);
		return CLOUDFLARE;
	}
}

/** Whether OpenRouter takes this key. */
export async function isKey(key: string): Promise<boolean> {
	const r = await fetch(`${OPENROUTER}/key`, { headers: { authorization: `Bearer ${key}` }, signal: AbortSignal.timeout(10_000) });
	await r.body?.cancel();
	if (!r.ok && r.status !== 401 && r.status !== 403) throw new Error(`OpenRouter answered ${r.status}`);
	return r.ok;
}

/** The words of a recording (WAV); empty if nobody spoke. Without a `language` (its code) the model finds out itself. */
export function writeDown(env: AppEnv, model: string, recording: ArrayBuffer, language: string | undefined, key: string | undefined): Promise<string> {
	const text = model === WHISPER ? whisper(env, recording, language) : model === NOVA ? nova(env, recording, language) : openRouter(model, recording, language, key);
	return Promise.race([
		text.then((t) => t.trim()),
		scheduler.wait(MAX_MS).then((): never => {
			throw new Error(`No answer within ${MAX_MS / 1000} seconds`);
		}),
	]);
}

async function whisper(env: AppEnv, recording: ArrayBuffer, language?: string): Promise<string> {
	// Without the filter it hears "Thank you." in a silence.
	const { text } = await run<{ text?: string }>(env, WHISPER, { audio: base64(recording), vad_filter: true, condition_on_previous_text: false, ...(language && { language }) });
	return text ?? "";
}

async function nova(env: AppEnv, recording: ArrayBuffer, language?: string): Promise<string> {
	const { results } = await run<{ results?: { channels?: { alternatives?: { transcript?: string }[] }[] } }>(env, NOVA, { audio: { body: new Response(recording).body, contentType: "audio/wav" }, smart_format: true, ...(language ? { language } : { detect_language: true }) });
	return results?.channels?.[0]?.alternatives?.[0]?.transcript ?? "";
}

async function openRouter(model: string, recording: ArrayBuffer, language?: string, key?: string): Promise<string> {
	if (!key) throw new Error("It needs your OpenRouter key");
	const r = await fetch(`${OPENROUTER}/audio/transcriptions`, {
		method: "POST",
		headers: { authorization: `Bearer ${key}`, "content-type": "application/json" },
		body: JSON.stringify({ model, input_audio: { data: base64(recording), format: "wav" }, ...(language && { language }) }),
		signal: AbortSignal.timeout(MAX_MS),
	});
	const answer = await r.text();
	let said: { text?: string; error?: { message?: string } } = {};
	try {
		said = Object(JSON.parse(answer));
	} catch {}
	if (!r.ok || said.error || typeof said.text !== "string") throw new Error(said.error?.message ?? `OpenRouter answered ${r.status}`);
	return said.text;
}

const run = <T>(env: AppEnv, model: string, input: object) => env.AI.run(model as keyof AiModels, input as never) as Promise<T>;
