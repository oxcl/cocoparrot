// Who does what AI is used for, as it is chosen in Coco Cloud for every app at once. The settings are the ones workers/ai reads
// (docs/ai/API.md, "Provider").
import { liveLogin } from "@coco/ai-worker";
import { HttpError } from "@coco/worker-kit";
import { type AiSettings, knownOf, saveAi } from "./apps";
import { aiOf, envOf, type CocoEnv, type Waiting } from "./env";

export const PARTS_OF_AI = { text: "AI", voice: "VOICE", search: "SEARCH", decide: "DECIDE", live: "LIVE" } as const;
export type AiPart = keyof typeof PARTS_OF_AI;
export const isAiPart = (name: string): name is AiPart => Object.hasOwn(PARTS_OF_AI, name);

/** Who may be chosen for each; "own" is a service of the person's own, by its address. */
const CHOICES: Record<AiPart, readonly string[]> = {
	text: ["cloudflare", "chatgpt", "own", "off"],
	voice: ["cloudflare", "chatgpt", "own", "off"],
	search: ["chatgpt", "exa", "tinyfish", "off"],
	decide: ["cloudflare", "llm", "own", "off"],
	live: ["chatgpt", "off"],
};
const WITH_KEY = ["own", "exa", "tinyfish"];

export interface AiChoice {
	/** One of CHOICES, or "" while nothing was chosen. */
	who: string;
	url: string;
	model: string;
	hasKey: boolean;
}

/** What is in force: chosen here, or given when the server was installed. */
async function settingsOf(env: CocoEnv): Promise<AiSettings> {
	const given = Object.entries(env).filter((e): e is [string, string] => typeof e[1] === "string" && /^(AI|VOICE|SEARCH|DECIDE|LIVE)_(URL|MODEL|KEY)$/.test(e[0]));
	return { ...Object.fromEntries(given), ...(await knownOf(env)).ai };
}

export const hasChatGpt = (env: CocoEnv): boolean => !!(env as { CHATGPT_LOGIN?: string }).CHATGPT_LOGIN;

export async function aiChoices(env: CocoEnv): Promise<Record<AiPart, AiChoice>> {
	const now = await settingsOf(env);
	const choice = (part: AiPart): AiChoice => {
		const [url, model, key] = ["URL", "MODEL", "KEY"].map((what) => now[`${PARTS_OF_AI[part]}_${what}`] ?? "");
		const own = !!url && !CHOICES[part].includes(url);
		return { who: own ? "own" : url, url: own ? url : "", model: own ? model : "", hasKey: !!key };
	};
	return { text: choice("text"), voice: choice("voice"), search: choice("search"), decide: choice("decide"), live: choice("live") };
}

/** What works now, for the apps: a feature asks this before it starts. */
export async function aiWorks(env: CocoEnv, ctx: Waiting): Promise<Record<AiPart, boolean>> {
	const ai = aiOf(env, ctx, (await knownOf(env)).ai);
	const [text, voice, search, decide, live] = await Promise.all([ai.writes(), ai.hears(), ai.searches(), ai.decides(), ai.talks()]);
	return { text, voice, search, decide, live };
}

/** What Coco Cloud on the phone gives the app that talks. `refused`: the access OpenAI just didn't take. */
export async function liveAccess(env: CocoEnv, ctx: Waiting, refused?: string) {
	const login = await liveLogin(envOf("ai", env, ctx, await knownOf(env)), refused);
	if ("error" in login) throw new HttpError(login.status === 501 ? 409 : 502, login.message ?? "Live conversation doesn't work right now");
	return login;
}

export interface Asked {
	who: string;
	url?: string;
	model?: string;
	/** Empty: the one that is there stays. */
	key?: string;
}

const line = (v: unknown, max: number): string => {
	const text = typeof v === "string" ? v.trim() : "";
	if (text.length > max || /[\r\n\0]/.test(text)) throw new HttpError(400, "That is too long, or has more than one line");
	return text;
};

/** Sets who does it. A service with a key is asked once first, so that a wrong key or model is told now and not at the first use. */
export async function chooseAi(env: CocoEnv, ctx: Waiting, userId: number, part: AiPart, asked: Asked): Promise<void> {
	const { who } = asked;
	if (!CHOICES[part].includes(who)) throw new HttpError(400, "Choose one of these");
	if (who === "chatgpt" && !hasChatGpt(env)) throw new HttpError(409, "ChatGPT isn't signed in on your server yet. Do that once in the Coco Cloud app");
	const prefix = PARTS_OF_AI[part];
	const before = await settingsOf(env);
	const next: AiSettings = { ...(await knownOf(env)).ai, [`${prefix}_URL`]: who, [`${prefix}_MODEL`]: "", [`${prefix}_KEY`]: "" };
	if (WITH_KEY.includes(who)) {
		if (who === "own") {
			const url = line(asked.url, 500);
			if (!URL.canParse(url) || new URL(url).protocol !== "https:" || new URL(url).username) throw new HttpError(400, "The address must begin with https://");
			next[`${prefix}_URL`] = url.replace(/\/+$/, "");
			next[`${prefix}_MODEL`] = line(asked.model, 200);
			if (!next[`${prefix}_MODEL`]) throw new HttpError(400, "Which model? The service lists their names");
		}
		// A key is only ever sent where it was meant to go.
		const same = before[`${prefix}_URL`] === next[`${prefix}_URL`];
		next[`${prefix}_KEY`] = line(asked.key, 1000) || (same ? (before[`${prefix}_KEY`] ?? "") : "");
		if (!next[`${prefix}_KEY`] && who !== "own") throw new HttpError(400, "The key is missing");
		await tryIt(env, ctx, userId, part, next);
	}
	await saveAi(env, next);
}

async function tryIt(env: CocoEnv, ctx: Waiting, userId: number, part: AiPart, settings: AiSettings): Promise<void> {
	const ai = aiOf(env, ctx, settings);
	const says =
		part === "text"
			? await ai.step({ userId, feature: "assistant", messages: [{ role: "user", content: "Say hello." }], tools: [], maxTokens: 50 })
			: part === "search"
				? await ai.search({ userId, query: "hello", max: 1 })
				: part === "decide"
					? await ai.decide({ userId, about: "The sky is blue.", questions: { blue: { ask: "Is the sky blue?" } } })
					: // One second of silence.
						await ai.transcribe({ userId, audio: silence(), type: "audio/wav" });
	// Silence may well have no words.
	if ("error" in says && !(part === "voice" && says.status < 500)) throw new HttpError(502, "The service didn't answer as it should, so nothing was changed. Check the address, the model and the key");
}

/** A WAV file: 16 kHz, 16 bits, one channel. */
function silence(): Uint8Array {
	const samples = 16_000;
	const file = new Uint8Array(44 + samples * 2);
	const view = new DataView(file.buffer);
	const word = (at: number, text: string) => [...text].forEach((ch, i) => view.setUint8(at + i, ch.charCodeAt(0)));
	word(0, "RIFF");
	view.setUint32(4, 36 + samples * 2, true);
	word(8, "WAVEfmt ");
	view.setUint32(16, 16, true);
	view.setUint16(20, 1, true);
	view.setUint16(22, 1, true);
	view.setUint32(24, 16_000, true);
	view.setUint32(28, 32_000, true);
	view.setUint16(32, 2, true);
	view.setUint16(34, 16, true);
	word(36, "data");
	view.setUint32(40, samples * 2, true);
	return file;
}
