// Voice to text. The person chooses in Coco Hub who does it, apart from who answers in text (llm.ts); without a choice of its own it
// goes with that one, where that one can hear.
import type { AiError, TranscribeRequest, TranscribeResult } from "@coco/ai-sdk";
import { base64 } from "@coco/worker-kit/encoding";
import { ProviderError } from "./call";
import { askChatGpt } from "./chatgpt";
import { AUDIO_TYPES, MAX_AUDIO_BYTES, TRANSCRIBE_TIMEOUT_MS } from "./limits";
import { unavailable, USER_AGENT, type LlmEnv } from "./llm";

export interface VoiceEnv extends LlmEnv {
	/** As AI_URL: "cloudflare", "chatgpt", "off", or the address of a service with OpenAI's /audio/transcriptions. */
	VOICE_URL?: string;
	VOICE_MODEL?: string;
	VOICE_KEY?: string;
}

const WHISPER = "@cf/openai/whisper-large-v3-turbo";

/** "off", "cloudflare", "chatgpt" or the address of the person's own service. */
export function voiceOf(env: VoiceEnv): string {
	if (env.VOICE_URL) return env.VOICE_URL;
	if (env.AI_URL === "chatgpt") return "chatgpt";
	// A language model of the person's own doesn't hear.
	return env.AI_URL && env.AI_URL !== "cloudflare" ? "off" : "cloudflare";
}

export async function transcribe(env: VoiceEnv, req: TranscribeRequest): Promise<TranscribeResult | AiError> {
	const type = typeof req?.type === "string" ? req.type.split(";")[0].trim().toLowerCase() : "";
	const extension = Object.hasOwn(AUDIO_TYPES, type) ? AUDIO_TYPES[type] : undefined;
	if (!extension || !(req.audio instanceof Uint8Array) || !req.audio.length || (req.language !== undefined && !/^[a-z]{2,3}$/.test(req.language)))
		return { error: "invalid_request", status: 400, message: "Bad recording" };
	if (req.audio.length > MAX_AUDIO_BYTES) return { error: "too_large", status: 413, message: "The recording is too long" };
	const who = voiceOf(env);
	try {
		const text = who === "cloudflare" ? await whisper(env, req) : await upload(env, who, req, type, `voice.${extension}`);
		if (typeof text !== "string") throw new ProviderError("empty");
		return { text: text.trim() };
	} catch (e) {
		return { error: "ai_unavailable", status: 502, message: unavailable(who.startsWith("https:") ? "own voice" : `${who} voice`, e).message };
	}
}

async function whisper(env: VoiceEnv, { audio, language }: TranscribeRequest): Promise<unknown> {
	if (!env.AI) throw new ProviderError("no_binding");
	try {
		const input = { audio: base64(audio), vad_filter: true, ...(language ? { language } : {}) };
		return ((await env.AI.run(WHISPER as never, input as never, { signal: AbortSignal.timeout(TRANSCRIBE_TIMEOUT_MS) } as never)) as { text?: unknown }).text;
	} catch {
		throw new ProviderError("workers_ai"); // most often the day's free share is used up
	}
}

async function upload(env: VoiceEnv, who: string, { audio, language }: TranscribeRequest, type: string, name: string): Promise<unknown> {
	const form = new FormData();
	form.set("file", new File([audio as Uint8Array<ArrayBuffer>], name, { type }));
	if (language) form.set("language", language);
	const r = who === "chatgpt" ? await askChatGpt(env, "/transcribe", TRANSCRIBE_TIMEOUT_MS, { body: form }) : await own(env, who, form);
	const body = await r.json<{ text?: unknown }>().catch(() => {
		throw new ProviderError("bad_json");
	});
	return body?.text;
}

async function own(env: VoiceEnv, url: string, form: FormData): Promise<Response> {
	form.set("model", env.VOICE_MODEL ?? "");
	form.set("response_format", "json");
	let r: Response;
	try {
		r = await fetch(`${url.replace(/\/+$/, "").replace(/\/audio\/transcriptions$/, "")}/audio/transcriptions`, {
			method: "POST",
			headers: { "User-Agent": USER_AGENT, ...(env.VOICE_KEY ? { Authorization: `Bearer ${env.VOICE_KEY}` } : {}) },
			body: form,
			signal: AbortSignal.timeout(TRANSCRIBE_TIMEOUT_MS),
		});
	} catch {
		throw new ProviderError("network");
	}
	if (r.ok) return r;
	await r.body?.cancel().catch(() => {});
	throw new ProviderError(`http_${r.status}`);
}
