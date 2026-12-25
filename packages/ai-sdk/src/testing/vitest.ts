// Node-side helper for a product's vitest.config.mts: the fake Coco AI as a Miniflare auxiliary worker.
//
//   import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
//   cloudflareTest({
//     wrangler: { configPath: "./wrangler.jsonc" },   // declares services: [{ binding: "AI", service: "coco-ai", entrypoint: "AiService" }]
//     miniflare: { workers: [fakeAuthWorker(), fakeAiWorker()] },
//   })
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";

export const FAKE_AI_SCRIPT = fileURLToPath(new URL("./fake-ai-service.js", import.meta.url));
const MODEL_SCRIPT = fileURLToPath(new URL("./scripted-model.js", import.meta.url));

export function fakeAiWorker() {
	return {
		name: "coco-ai",
		// Miniflare doesn't follow imports: every module is listed, the entry first.
		modules: [FAKE_AI_SCRIPT, MODEL_SCRIPT].map((path) => ({ type: "ESModule" as const, path })),
		modulesRoot: dirname(FAKE_AI_SCRIPT),
		compatibilityDate: "2026-12-01",
		compatibilityFlags: ["nodejs_compat"],
	};
}
