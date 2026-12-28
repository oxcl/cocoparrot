// Every limit of Coco AI in one place. The SDK exports the ones clients can see (packages/ai-sdk).
import { AI_LIMITS, type StepRequest } from "@coco/ai-sdk";

export const MAX_TEXTS = AI_LIMITS.maxTexts;
export const MAX_CHARS_PER_TEXT = AI_LIMITS.maxCharsPerText;
export const MAX_CHARS_PER_REQUEST = AI_LIMITS.maxCharsPerRequest;
export const MAX_DOCUMENT_BYTES = AI_LIMITS.maxDocumentBytes;
export const MAX_DOCUMENT_CHARS = AI_LIMITS.maxDocumentChars;
export const MAX_DOCUMENT_SEGMENTS = AI_LIMITS.maxDocumentSegments;

/**
 * How much of a document is read, to stay within a Worker's memory whatever a mail holds: tags and texts of HTML,
 * characters of plain text. Far more than MAX_DOCUMENT_CHARS of words need; the rest stays as it is (`truncated`).
 */
export const MAX_PIECES = 100_000;
export const MAX_PLAIN_CHARS = 500_000;

/** The most tokens an answer may have (max_tokens). */
export const MAX_ANSWER_TOKENS = 16_000;
/** Texts are packed into one call until its answer is expected to need this much: half the maximum, for estimates that are off. */
export const BATCH_TOKENS = 8_000;
/** LLM calls of one request at the same time. */
export const PARALLEL_CALLS = 3;

/** What may be sent as speech, and what a file of it is called: the services look at the name. */
export const AUDIO_TYPES: Record<string, string> = { "audio/webm": "webm", "audio/ogg": "ogg", "audio/mp4": "m4a", "audio/mpeg": "mp3", "audio/wav": "wav", "audio/flac": "flac" };
export const MAX_AUDIO_BYTES = AI_LIMITS.maxAudioBytes;
export const TRANSCRIBE_TIMEOUT_MS = 120_000;

export const MAX_DECIDE_CHARS = AI_LIMITS.maxDecideChars;
export const MAX_QUESTIONS = AI_LIMITS.maxQuestions;
/** Somebody waits for a notification meanwhile. */
export const DECIDE_TIMEOUT_MS = 6_000;
/** A language model in its place: all tries together, and how many. */
export const LLM_DECIDE_MS = 15_000;
export const LLM_DECIDE_TRIES = 3;

export const MAX_STEP_CHARS = AI_LIMITS.maxStepChars;
export const MAX_STEP_TOOLS = AI_LIMITS.maxStepTools;
/** By feature: the most tokens one model turn may write, and how long the provider may take for it. Nobody waits for `work` in front of a screen. */
export const STEP: Record<StepRequest["feature"], { maxTokens: number; timeoutMs: number }> = {
	search: { maxTokens: AI_LIMITS.maxStepTokens, timeoutMs: 25_000 },
	assistant: { maxTokens: AI_LIMITS.maxStepTokens, timeoutMs: 25_000 },
	work: { maxTokens: AI_LIMITS.maxWorkTokens, timeoutMs: 180_000 },
};

export const MAX_QUERY_CHARS = AI_LIMITS.maxQueryChars;
export const MAX_SEARCH_RESULTS = AI_LIMITS.maxSearchResults;
export const SEARCH_TIMEOUT_MS = 60_000;
export const MAX_PAGE_CHARS = AI_LIMITS.maxPageChars;
/** Of a page fetched by ourselves; a longer one is read up to here. */
export const MAX_PAGE_BYTES = 3 * 1024 * 1024;
export const PAGE_TIMEOUT_MS = 15_000;
/** By the service, which may open it in a browser. */
export const READ_TIMEOUT_MS = 100_000;
