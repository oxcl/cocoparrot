// The RPC contract of Coco AI (workers/ai, entrypoint "AiService"). Product workers bind it as
//   "services": [{ "binding": "AI", "service": "coco-ai", "entrypoint": "AiService" }]
// and never see the LLM provider, its key or the cache. Expected failures come back as AiError values, not exceptions.

/** Hard limits (checked in Coco AI; the product routes report them as 400/413). */
export const AI_LIMITS = {
	maxTexts: 50,
	maxCharsPerText: 8_000,
	maxCharsPerRequest: 40_000,
	/** A document request: the whole body. Mails carry their inline pictures as data: URIs, which costs nothing to translate. */
	maxDocumentBytes: 8 * 1024 * 1024,
	/** A document is translated from its start up to this much text; the rest stays as it is (`truncated`). */
	maxDocumentChars: 60_000,
	/** … and up to this many pieces of text (paragraphs, table cells, buttons). */
	maxDocumentSegments: 1_500,
	/** One model turn (`step`): characters of messages and tool schemas, number of tools, completion tokens (and of the feature `work`). */
	maxStepChars: 800_000,
	/** One recording for transcribe: over an hour of speech as phones and browsers record it. */
	maxAudioBytes: 20 * 1024 * 1024,
	maxStepTools: 16,
	maxStepTokens: 4_000,
	maxWorkTokens: 16_000,
	/** One decision: characters of what it is about and of the questions together, and questions. */
	maxDecideChars: 20_000,
	maxQuestions: 10,
	/** One web search: characters of the query, and results. */
	maxQueryChars: 1_000,
	maxSearchResults: 10,
	/** The text of a page that was read; the rest is cut off (`truncated`). */
	maxPageChars: 60_000,
} as const;

export interface TranslateRequest {
	/** Who asks (Identity.userId): part of the session id the provider sees. */
	userId: number;
	/** Target language, BCP-47 primary tag ("en", "hy", "pt-BR"). */
	target: string;
	texts: string[];
	/** Known source language; the model still reports `from`. */
	source?: string;
	/** Retranslate: ignore the cached answer and replace it with a new one. */
	fresh?: boolean;
}

export interface TranslatedItem {
	/** The translation (the text unchanged when it already was in the target language). */
	text: string;
	/** Detected source language, lowercase primary code ("hy", "fa", "en"). */
	from: string;
}

export interface TranslateResult {
	target: string;
	/** Same order as the request's `texts`. */
	items: TranslatedItem[];
}

/** A whole mail or page: subject, body or both. The body is `html` or `text`, not both. */
export interface TranslateDocumentRequest {
	userId: number;
	target: string;
	subject?: string;
	html?: string;
	text?: string;
	/** Retranslate the whole document (see TranslateRequest.fresh). */
	fresh?: boolean;
}

export interface TranslateDocumentResult {
	target: string;
	/** The language most of the translated text was in; the target's when there was nothing to translate. */
	from: string;
	/** The fields of the request, with only their words replaced (escaped in `html`). */
	subject?: string;
	html?: string;
	text?: string;
	/** The document was longer than AI_LIMITS allows: its end is not translated. */
	truncated: boolean;
}

export type AiErrorCode =
	| "invalid_request" // 400: bad target / texts / document
	| "too_large" // 413: over a per-request cap
	| "page_gone" // 410: the site says that there is no such page (404 or 410)
	| "page_unreadable" // 422: a page that couldn't be read (blocked, behind a sign-in, empty, not public): it may well be there
	| "ai_used_up" // 429: what the person's plan or key allows is used up, for now (`retryAt`)
	| "ai_off" // 501: the person turned AI (or voice to text, or web search) off
	| "ai_unavailable"; // 502: the provider failed

export interface AiError {
	error: AiErrorCode;
	status: 400 | 410 | 413 | 422 | 429 | 501 | 502;
	/** Safe to show to the caller (never provider output or keys). */
	message?: string;
	/** With `ai_used_up`, when the service said it: from when on it answers again (ms since 1970). */
	retryAt?: number;
}

export function isAiError(v: unknown): v is AiError {
	return typeof v === "object" && v !== null && typeof (v as AiError).error === "string" && typeof (v as AiError).status === "number";
}

/** A tool call of the model; `arguments` is the JSON text it wrote (not necessarily valid). */
export interface ToolCall {
	id: string;
	name: string;
	arguments: string;
}

/** The provider-neutral message history of a tool-calling run. Every `toolCalls` entry is answered by one `tool` message. */
export type ChatMessage =
	| { role: "system" | "user"; content: string }
	| { role: "assistant"; content: string; toolCalls?: ToolCall[] }
	| { role: "tool"; toolCallId: string; content: string };

export interface ToolSpec {
	name: string;
	description: string;
	/** JSON schema of the arguments (an object). */
	parameters: Record<string, unknown>;
}

export type ToolChoice = "auto" | "required" | { name: string };

/** ONE model turn of an agent loop; the loop itself (`runAgent`) runs in the product. */
export interface StepRequest {
	/** Who asks; as above. */
	userId: number;
	/** What it is for; part of the session id the provider sees. `work` is judging and writing: the best model there is, and time for it. */
	feature: "search" | "assistant" | "work";
	messages: ChatMessage[];
	tools: ToolSpec[];
	toolChoice?: ToolChoice;
	maxTokens: number;
}

export interface StepResult {
	text: string;
	toolCalls: ToolCall[];
	/** Prompt and completion tokens as the provider counted them, when it said so. */
	tokens?: number;
}

/** Speech to write down: a whole recording. */
export interface TranscribeRequest {
	/** Who asks; as above. */
	userId: number;
	/** At most AI_LIMITS.maxAudioBytes. */
	audio: Uint8Array;
	/** `audio/webm`, `audio/ogg`, `audio/mp4`, `audio/mpeg`, `audio/wav` or `audio/flac`; what follows a `;` doesn't matter. */
	type: string;
	/** The language spoken (ISO 639, `fa`), when it is known. */
	language?: string;
}

export interface TranscribeResult {
	/** Empty when nothing was said. */
	text: string;
}

/** Something to answer with yes or no. */
export interface Question {
	ask: string;
	/** When the answer is yes, and when no. Both or neither. */
	yes?: string;
	no?: string;
}

export interface DecideRequest {
	/** Who asks; as above. */
	userId: number;
	/** What the questions are about. A stranger may have written it: the questions have to say so. */
	about: string;
	/** By name: up to 64 letters, digits, _ and -. At most AI_LIMITS.maxQuestions. */
	questions: Record<string, Question>;
}

export interface DecideResult {
	/** Of each question how likely yes is, 0 to 1; null when the model wouldn't say. */
	answers: Record<string, number | null>;
}

export interface SearchRequest {
	/** Who asks; as above. */
	userId: number;
	/** At most AI_LIMITS.maxQueryChars. */
	query: string;
	/** At most AI_LIMITS.maxSearchResults; 8 when left out. */
	max?: number;
}

export interface WebResult {
	title: string;
	url: string;
	/** What the page says about the query, in a few sentences; may be empty. */
	text: string;
	/** As the service wrote it, mostly ISO 8601. */
	publishedAt?: string;
}

export interface SearchResult {
	results: WebResult[];
}

export interface ReadRequest {
	/** Who asks; as above. */
	userId: number;
	/** An http(s) address on the public internet. */
	url: string;
}

export interface ReadResult {
	/** Where the page was, after its redirects. */
	url: string;
	title: string;
	/** Its words, without markup (some services answer in Markdown). */
	text: string;
	truncated: boolean;
}

export interface AiServiceMethods {
	translate(req: TranslateRequest): Promise<TranslateResult | AiError>;
	translateDocument(req: TranslateDocumentRequest): Promise<TranslateDocumentResult | AiError>;
	step(req: StepRequest): Promise<StepResult | AiError>;
	/** Whether anyone reads and writes here: translations, agents. */
	writes(): Promise<boolean>;
	/** Whether anyone writes down speech here: asked before somebody speaks. */
	hears(): Promise<boolean>;
	transcribe(req: TranscribeRequest): Promise<TranscribeResult | AiError>;
	/** Whether anyone answers yes or no here. */
	decides(): Promise<boolean>;
	decide(req: DecideRequest): Promise<DecideResult | AiError>;
	/** Whether anyone searches the web here. */
	searches(): Promise<boolean>;
	search(req: SearchRequest): Promise<SearchResult | AiError>;
	/** Whether there is a live model to talk with. */
	talks(): Promise<boolean>;
	/** The text of a page. Works also where nobody searches. */
	read(req: ReadRequest): Promise<ReadResult | AiError>;
}

export interface AiServiceRpc extends AiServiceMethods, Rpc.WorkerEntrypointBranded {}
export type AiBinding = Service<AiServiceRpc>;
