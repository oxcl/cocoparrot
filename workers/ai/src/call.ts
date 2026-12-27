// What a call to any provider takes, and how it fails.
export interface CallOptions {
	/** How long the provider may take for the whole answer. */
	timeoutMs: number;
	/** `sessionId(feature, userId)`: which calls belong together. */
	session: string;
	/** Judging and writing: the best model there is, and it may think. */
	work?: boolean;
}

export interface LlmRequest {
	messages: object[];
	tools?: { type: "function"; function: { name: string } }[];
	tool_choice?: string | { type: "function"; function: { name: string } };
	maxTokens: number;
}

/** `kind` is for the log: never the provider's text, the prompt or the key. */
export class ProviderError extends Error {
	/** `retryAt`: with "limit", from when on it answers again (ms since 1970), if that is known. */
	constructor(readonly kind: string, readonly retryAt?: number) {
		super(kind);
	}
}

/** What a service's refusal means. 402: no credit; 429: too much for now. */
export function refused(r: Response): ProviderError {
	const seconds = Number(r.headers.get("retry-after") ?? NaN);
	return r.status === 402 || r.status === 429 ? new ProviderError("limit", seconds > 0 ? Date.now() + seconds * 1000 : undefined) : new ProviderError(`http_${r.status}`);
}
