// What a call to any provider takes, and how it fails.
export interface CallOptions {
	/** How long the provider may take for the whole answer. */
	timeoutMs: number;
	/** `sessionId(feature, userId)`: which calls belong together. */
	session: string;
}

export interface LlmRequest {
	messages: object[];
	tools?: { type: "function"; function: { name: string } }[];
	tool_choice?: string | { type: "function"; function: { name: string } };
	maxTokens: number;
}

/** `kind` is for the log: never the provider's text, the prompt or the key. */
export class ProviderError extends Error {
	constructor(readonly kind: string) {
		super(kind);
	}
}
