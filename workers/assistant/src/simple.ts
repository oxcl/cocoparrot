// The simple voice, for when the plan's voice time is used up: the phone sends a finished recording, dictation writes it
// down, a text model answers, and the phone reads the answer aloud.
import { isAiError, type ChatMessage } from "@coco/ai-sdk";
import { DICTATION, OpenAiError, ORIGINATOR, type AppEnv } from "./lib";
import { simpleInstructions, type Choices } from "./voice";

const MAX_TURNS = 30;
const MAX_TURN_CHARS = 4000;
const DICTATION_TIMEOUT_MS = 15_000;
const MAX_ANSWER_TOKENS = 600;

export type Turn = { role: "user" | "assistant"; text: string };
/** With `text` when the phone wrote down by itself what was said. */
export type AskRequest = Choices & { conversation: string; text?: string; locked?: unknown };

export async function dictate(headers: Record<string, string>, recording: Blob): Promise<string> {
	const body = new FormData();
	body.append("file", new File([recording], "audio.wav", { type: "audio/wav" }));
	const r = await fetch(DICTATION, { method: "POST", headers: { ...headers, originator: ORIGINATOR }, body, signal: AbortSignal.timeout(DICTATION_TIMEOUT_MS) });
	const answer = await r.text();
	if (!r.ok) throw OpenAiError.refused("the dictation", r.status, answer);
	return String(JSON.parse(answer).text ?? "").trim();
}

/** Answers what was `said`, knowing what was said `before` it and the `memory` of other conversations. `done`: what the phone did about it. */
export async function answerTo(env: AppEnv, userId: number, said: string, choices: Choices, { before, memory }: { before: Turn[]; memory?: string }, done?: string): Promise<{ text: string; language?: string }> {
	const messages: ChatMessage[] = [
		{ role: "system", content: simpleInstructions(choices, memory, done) },
		...before.slice(-MAX_TURNS).map((t) => ({ role: t.role, content: t.text.slice(0, MAX_TURN_CHARS) })),
		{ role: "user", content: said },
	];
	const r = await env.AI.step({ userId, feature: "assistant", messages, tools: [], maxTokens: MAX_ANSWER_TOKENS });
	if (isAiError(r)) throw new Error(`Coco AI: ${r.error}`);
	return spoken(r.text);
}

/** Takes the language off the front, and what a voice would stumble over. */
export function spoken(answer: string): { text: string; language?: string } {
	const [, language, rest] = /^\s*\[([a-z]{2,3})(?:-[a-z]+)?\]\s*([\s\S]*)$/i.exec(answer) ?? [];
	const text = (rest ?? answer).replace(/[*_#`]+/g, "").trim();
	return { text, ...(language && { language: language.toLowerCase() }) };
}
