// Coco AI: LLM features for the Coco suite (translation, one model turn of an agent, voice to text, web search). Not reachable from the internet: product workers use the
// AiService RPC entrypoint over a service binding (packages/ai-sdk, docs/ai/API.md). Only /health answers HTTP.
import { WorkerEntrypoint } from "cloudflare:workers";
import type { AiError, AiServiceMethods, DecideRequest, DecideResult, ReadRequest, ReadResult, SearchRequest, SearchResult, StepRequest, StepResult, TranscribeRequest, TranscribeResult, TranslateDocumentRequest, TranslateDocumentResult, TranslateRequest, TranslateResult } from "@coco/ai-sdk";
import { decide, decidesOf, type DecideEnv } from "./decide";
import { type LiveEnv, talks } from "./live";
import { providerOf } from "./llm";
import { step } from "./step";
import { transcribe, voiceOf, type VoiceEnv } from "./transcribe";
import { translate, translateDocument } from "./translate";
import type { TranslateEnv } from "./translator";
import { read, search, searchOf, type SearchEnv } from "./web";

export { ChatGptLogin } from "./chatgpt";
export { liveLogin } from "./live";

export class AiService extends WorkerEntrypoint<TranslateEnv & VoiceEnv & SearchEnv & DecideEnv & LiveEnv> implements AiServiceMethods {
	translate(req: TranslateRequest): Promise<TranslateResult | AiError> {
		return this.finish(() => translate(this.env, req));
	}

	translateDocument(req: TranslateDocumentRequest): Promise<TranslateDocumentResult | AiError> {
		return this.finish(() => translateDocument(this.env, req));
	}

	step(req: StepRequest): Promise<StepResult | AiError> {
		return this.finish(() => step(this.env, req));
	}

	async writes(): Promise<boolean> {
		return providerOf(this.env) !== null;
	}

	async hears(): Promise<boolean> {
		return voiceOf(this.env) !== "off";
	}

	transcribe(req: TranscribeRequest): Promise<TranscribeResult | AiError> {
		return this.finish(() => transcribe(this.env, req), voiceOf(this.env) !== "off");
	}

	async searches(): Promise<boolean> {
		return searchOf(this.env) !== "off";
	}

	search(req: SearchRequest): Promise<SearchResult | AiError> {
		return this.finish(() => search(this.env, req), searchOf(this.env) !== "off");
	}

	async decides(): Promise<boolean> {
		return decidesOf(this.env) !== "off";
	}

	decide(req: DecideRequest): Promise<DecideResult | AiError> {
		return this.finish(() => decide(this.env, req), decidesOf(this.env) !== "off");
	}

	async talks(): Promise<boolean> {
		return talks(this.env);
	}

	read(req: ReadRequest): Promise<ReadResult | AiError> {
		return read(this.env, req);
	}

	/** An answer that is already paid for is stored even when the user has left the screen that asked. */
	private async finish<T>(start: () => Promise<T>, on = providerOf(this.env) !== null): Promise<T | AiError> {
		if (!on) return { error: "ai_off", status: 501, message: "AI is turned off" };
		const work = start();
		this.ctx.waitUntil(work.catch(() => {}));
		return work;
	}
}

export default {
	async fetch(request) {
		if (new URL(request.url).pathname === "/health") return Response.json({ status: "ok", time: new Date().toISOString() });
		return Response.json({ error: "Not found" }, { status: 404 });
	},
} satisfies ExportedHandler<TranslateEnv>;
