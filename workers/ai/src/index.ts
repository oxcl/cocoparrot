// Coco AI: LLM features for the Coco suite (translation, one model turn of an agent). Not reachable from the internet: product workers use the
// AiService RPC entrypoint over a service binding (packages/ai-sdk, docs/ai/API.md). Only /health answers HTTP.
import { WorkerEntrypoint } from "cloudflare:workers";
import type { AiError, AiServiceMethods, StepRequest, StepResult, TranslateDocumentRequest, TranslateDocumentResult, TranslateRequest, TranslateResult } from "@coco/ai-sdk";
import { providerOf } from "./llm";
import { step } from "./step";
import { translate, translateDocument } from "./translate";
import type { TranslateEnv } from "./translator";

export class AiService extends WorkerEntrypoint<TranslateEnv> implements AiServiceMethods {
	translate(req: TranslateRequest): Promise<TranslateResult | AiError> {
		return this.finish(() => translate(this.env, req));
	}

	translateDocument(req: TranslateDocumentRequest): Promise<TranslateDocumentResult | AiError> {
		return this.finish(() => translateDocument(this.env, req));
	}

	step(req: StepRequest): Promise<StepResult | AiError> {
		return this.finish(() => step(this.env, req));
	}

	/** An answer that is already paid for is stored even when the user has left the screen that asked. */
	private async finish<T>(start: () => Promise<T>): Promise<T | AiError> {
		if (!providerOf(this.env)) return { error: "ai_off", status: 501, message: "AI is turned off" };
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
