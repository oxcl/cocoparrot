// Yes or no: decision models answer questions about something with a probability, fast and for next to nothing. The person chooses in
// Coco Cloud who does it, apart from who answers in text (llm.ts); without a choice it is
// the one on their own Cloudflare account. Where there is none, the language model does it (llm-decide.ts).
import type { AiError, DecideRequest, DecideResult, Question } from "@coco/ai-sdk";
import { ProviderError, refused } from "./call";
import { DECIDE_TIMEOUT_MS, MAX_DECIDE_CHARS, MAX_QUESTIONS } from "./limits";
import { askLlm } from "./llm-decide";
import { providerOf, unavailable, USER_AGENT, workersAiError, type LlmEnv } from "./llm";

export interface DecideEnv extends LlmEnv {
	/** "cloudflare", "llm" (who answers in text), "off", or the address of a service: OpenRouter's, one that ends in /systemone, or one with OpenAI's /decisions. */
	DECIDE_URL?: string;
	DECIDE_MODEL?: string;
	DECIDE_KEY?: string;
}

/** On Workers AI. Its small sister clef-flash gives login codes and scams much the same probability. */
const CLEF = "clef-2";

/** "off", "cloudflare", "llm" or the address of a service. */
export function decidesOf(env: DecideEnv): string {
	const who = env.DECIDE_URL || (env.AI_URL === "off" ? "off" : env.AI ? "cloudflare" : "llm");
	return who === "llm" && !providerOf(env) ? "off" : who;
}

type Questions = [string, Question][];
/** Of each question the probability of yes, as the service wrote it. */
type Answers = Record<string, unknown>;

export async function decide(env: DecideEnv, req: DecideRequest): Promise<DecideResult | AiError> {
	const questions = Object.entries(req?.questions ?? {});
	const good = ([name, q]: [string, Question]) => /^[\w-]{1,64}$/.test(name) && typeof q?.ask === "string" && !!q.ask;
	if (typeof req?.about !== "string" || !req.about || !questions.length || questions.length > MAX_QUESTIONS || !questions.every(good))
		return { error: "invalid_request", status: 400, message: "Bad question" };
	if (req.about.length + JSON.stringify(questions).length > MAX_DECIDE_CHARS) return { error: "too_large", status: 413, message: "Too long to decide on" };
	const who = decidesOf(env);
	try {
		const answers = who === "cloudflare" ? await clef(env, req.about, questions) : who === "llm" ? await askLlm(env, req.userId, req.about, questions) : await service(env, who, req.about, questions);
		const probability = (v: unknown) => (typeof v === "number" && v >= 0 && v <= 1 ? v : null);
		return { answers: Object.fromEntries(questions.map(([name]) => [name, probability(Object.hasOwn(answers, name) ? answers[name] : null)])) };
	} catch (e) {
		return unavailable(who.startsWith("https:") ? "own decisions" : `${who} decisions`, e).answer;
	}
}

// ---------- The two ways to ask a decision model ----------

/** "System One", as TypeSafe (Jev), OpenRouter and Cloudflare speak it. */
const systemOne = (model: string, about: string, questions: Questions) => ({
	model,
	state: about,
	questions: Object.fromEntries(
		questions.map(([name, q]) => [name, { type: "noul", instructions: q.ask, ...(q.yes && q.no ? { criteria: { true: q.yes, false: q.no } } : {}) }]),
	),
});

/** A model may refuse to answer: then there is no `noul`. */
const fromSystemOne = (body: unknown): Answers => {
	const answers = (body as { answers?: Record<string, { noul?: unknown }> } | null)?.answers;
	if (!answers || typeof answers !== "object" || Array.isArray(answers)) throw new ProviderError("bad_output");
	return Object.fromEntries(Object.entries(answers).map(([name, a]) => [name, a?.noul]));
};

const openAi = (model: string, about: string, questions: Questions) => ({
	model,
	input: about,
	questions: questions.map(([name, q]) => ({ type: "predicate", name, instructions: [q.ask, q.yes && `Yes: ${q.yes}`, q.no && `No: ${q.no}`].filter(Boolean).join("\n") })),
});

const fromOpenAi = (body: unknown): Answers => {
	const answers = (body as { answers?: { name?: unknown; probability?: unknown }[] } | null)?.answers;
	if (!Array.isArray(answers)) throw new ProviderError("bad_output");
	return Object.fromEntries(answers.map((a) => [String(a?.name), a?.probability]));
};

async function clef(env: DecideEnv, about: string, questions: Questions): Promise<Answers> {
	if (!env.AI) throw new ProviderError("no_binding");
	let body: unknown;
	try {
		body = await env.AI.run(`@cf/cloudflare/${CLEF}` as never, systemOne(CLEF, about, questions) as never, { signal: AbortSignal.timeout(DECIDE_TIMEOUT_MS) } as never);
	} catch (e) {
		throw workersAiError(e);
	}
	return fromSystemOne(body);
}

async function service(env: DecideEnv, url: string, about: string, questions: Questions): Promise<Answers> {
	const address = url.replace(/\/+$/, "");
	const model = env.DECIDE_MODEL ?? "";
	const direct = address.endsWith("/systemone");
	const isSystemOne = direct || new URL(address).hostname === "openrouter.ai";
	let r: Response;
	try {
		r = await fetch(direct ? address : `${address.replace(/\/decisions$/, "")}/decisions`, {
			method: "POST",
			headers: { "Content-Type": "application/json", "User-Agent": USER_AGENT, ...(env.DECIDE_KEY ? { Authorization: `Bearer ${env.DECIDE_KEY}` } : {}) },
			body: JSON.stringify((isSystemOne ? systemOne : openAi)(model, about, questions)),
			signal: AbortSignal.timeout(DECIDE_TIMEOUT_MS),
		});
	} catch {
		throw new ProviderError("network");
	}
	if (!r.ok) {
		await r.body?.cancel().catch(() => {});
		throw refused(r);
	}
	const body = await r.json().catch(() => {
		throw new ProviderError("bad_json");
	});
	return (isSystemOne ? fromSystemOne : fromOpenAi)(body);
}
