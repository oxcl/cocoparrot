// The models that write down what was said: two on Workers AI, and others on the user's own accounts.
import { isDeepSeekKey } from "./answer";
import { base64, type AppEnv } from "./lib";

/** Those that need a key of the user. */
export const SERVICES = ["elevenlabs", "openrouter", "deepseek"] as const;
export type Service = (typeof SERVICES)[number];
export type Keys = Partial<Record<Service, string>>;

export interface Model {
	id: string;
	name: string;
	from: "cloudflare" | Service;
}

const WHISPER = "@cf/openai/whisper-large-v3-turbo";
const NOVA = "@cf/deepgram/nova-3";
/** Scribe v3 that names the voices registered in the account's speaker library, which only its website can fill. */
const SCRIBE_LIBRARY = "scribe_v3+library";
const FIXED: Model[] = [
	{ id: WHISPER, name: "Whisper Large v3 Turbo", from: "cloudflare" },
	{ id: NOVA, name: "Deepgram Nova 3", from: "cloudflare" },
	{ id: "scribe_v3", name: "Scribe v3", from: "elevenlabs" },
	{ id: SCRIBE_LIBRARY, name: "Scribe v3 with your speaker library", from: "elevenlabs" },
];
const OPENROUTER = "https://openrouter.ai/api/v1";
const ELEVENLABS = "https://api.elevenlabs.io/v1";
/** Where the page itself streams the microphone to (public/live.js). */
export const LIVE_HOST = "wss://api.elevenlabs.io";
const MAX_MS = 20_000;
/** What comes before the sound in the page's WAV files (public/sound.js). */
const WAV_HEADER = 44;

/** All there are. OpenRouter's come from its own list, so a new one is there by itself; none of them if it doesn't answer. */
export async function allModels(): Promise<Model[]> {
	try {
		const r = await fetch(`${OPENROUTER}/audio/transcriptions/models`, { cf: { cacheTtl: 3600, cacheEverything: true }, signal: AbortSignal.timeout(5000) });
		if (!r.ok) throw new Error(`HTTP ${r.status}`);
		const { data } = await r.json<{ data: { id: string; name: string }[] }>();
		return [...FIXED, ...data.map(({ id, name }): Model => ({ id, name, from: "openrouter" })).sort((a, b) => a.name.localeCompare(b.name))];
	} catch (e) {
		console.error("OpenRouter's models", e);
		return FIXED;
	}
}

/** Whether the service takes this key. */
export async function isKey(service: Service, key: string): Promise<boolean> {
	if (service === "deepseek") return isDeepSeekKey(key);
	const signal = AbortSignal.timeout(10_000);
	const r = service === "openrouter" ? await fetch(`${OPENROUTER}/key`, { headers: { authorization: `Bearer ${key}` }, signal }) : await fetch(`${ELEVENLABS}/user`, { headers: { "xi-api-key": key }, signal });
	const answer = await r.text();
	if (r.ok) return true;
	// A key that may only write down speech is refused here, and good.
	if (service === "elevenlabs" && answer.includes("missing_permissions")) return true;
	if (r.status === 401 || r.status === 403) return false;
	throw new Error(`${service} answered ${r.status}`);
}

/** The words of a recording (WAV); empty if nobody spoke. Without a `language` (its code) the model finds out itself. */
export function writeDown(env: AppEnv, model: Model, recording: ArrayBuffer, language: string | undefined, keys: Keys): Promise<string> {
	const write = async () => {
		if (model.id === WHISPER) return whisper(env, recording, language);
		if (model.id === NOVA) return nova(env, recording, language);
		const key = model.from !== "cloudflare" && keys[model.from];
		if (!key) throw new Error("It needs your key");
		return model.from === "elevenlabs" ? elevenLabs(model.id, recording, key, language) : openRouter(model.id, recording, key, language);
	};
	return Promise.race([
		write().then((t) => t.trim()),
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

async function openRouter(model: string, recording: ArrayBuffer, key: string, language?: string): Promise<string> {
	const r = await fetch(`${OPENROUTER}/audio/transcriptions`, {
		method: "POST",
		headers: { authorization: `Bearer ${key}`, "content-type": "application/json" },
		body: JSON.stringify({ model, input_audio: { data: base64(recording), format: "wav" }, ...(language && { language }) }),
		signal: AbortSignal.timeout(MAX_MS),
	});
	return textOf(r, (said) => said.error?.message);
}

async function elevenLabs(model: string, recording: ArrayBuffer, key: string, language?: string): Promise<string> {
	const body = new FormData();
	const library = model === SCRIBE_LIBRARY;
	body.append("model_id", "scribe_v3");
	// Without a header it answers sooner.
	body.append("file_format", "pcm_s16le_16");
	body.append("file", new File([recording.slice(WAV_HEADER)], "audio.pcm"));
	body.append("timestamps_granularity", library ? "word" : "none");
	if (library) for (const wanted of ["diarize", "use_speaker_library"]) body.append(wanted, "true");
	body.append("tag_audio_events", "false");
	if (language) body.append("language_code", language);
	const r = await fetch(`${ELEVENLABS}/speech-to-text`, { method: "POST", headers: { "xi-api-key": key }, body, signal: AbortSignal.timeout(MAX_MS) });
	return textOf(r, (said) => said.detail?.message, library);
}

/** Lets the page open one live connection to ElevenLabs without knowing the key. */
export async function livePass(key: string): Promise<string> {
	const r = await fetch(`${ELEVENLABS}/single-use-token/realtime_scribe`, { method: "POST", headers: { "xi-api-key": key }, signal: AbortSignal.timeout(10_000) });
	const { token, detail } = await r.json<{ token?: string; detail?: { message?: string } }>().catch(() => ({ token: undefined, detail: undefined }));
	if (!r.ok || !token) throw new Error(detail?.message ?? `ElevenLabs answered ${r.status}`);
	return token;
}

interface Said {
	text?: string;
	error?: { message?: string };
	detail?: { message?: string };
	words?: { text: string; type: string; speaker_id?: string | null }[];
}
/** The text in an answer, or why there is none. `speakers`: with who said it, as the service calls them. */
async function textOf(r: Response, why: (said: Said) => string | undefined, speakers = false): Promise<string> {
	const answer = await r.text();
	let said: Said = {};
	try {
		said = Object(JSON.parse(answer));
	} catch {}
	if (!r.ok || typeof said.text !== "string") throw new Error(why(said) ?? `The service answered ${r.status}`);
	if (!speakers || !said.words) return said.text;
	let last: string | null | undefined;
	return said.words.map((w) => (w.type === "word" && w.speaker_id !== last ? `[${(last = w.speaker_id) ?? "?"}] ${w.text}` : w.text)).join("");
}

export const run = <T>(env: AppEnv, model: string, input: object) => env.AI.run(model as keyof AiModels, input as never) as Promise<T>;
