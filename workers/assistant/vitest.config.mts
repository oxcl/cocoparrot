import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. Coco Auth is the fake of @coco/auth-sdk, and the models are
// a worker that answers what a test told it to.
const models = `
import { WorkerEntrypoint } from "cloudflare:workers";
let answers = {}, asked = [];
export class Models extends WorkerEntrypoint {
	set(a) { answers = a; asked = []; }
	asked() { return asked; }
	async run(model, input) {
		const { audio, ...rest } = input;
		asked.push({ model, input: rest });
		const a = answers[model];
		if (a === undefined) throw new Error("no such model");
		return typeof a === "string" ? new Response(a).body : a;
	}
}
export default { fetch: () => new Response("no") };`;

export default defineConfig(async () => ({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./wrangler.jsonc" },
			remoteBindings: false,
			miniflare: {
				bindings: { TEST_MIGRATIONS: await readD1Migrations("./migrations") },
				// What stops a model reaches the pretend one too.
				compatibilityFlags: ["enable_abortsignal_rpc"],
				// The real one can only be reached with an account.
				ai: { binding: "UNUSED" },
				serviceBindings: { AI: { name: "models", entrypoint: "Models" } },
				workers: [
					fakeAuthWorker({ sessionApp: "assistant", apps: ["assistant"], users: [{ id: 1, username: "owner", kind: "owner" }, { id: 5, username: "mallory", kind: "member", apps: [] }] }),
					{ name: "models", modules: true, script: models, compatibilityDate: "2026-12-01", compatibilityFlags: ["enable_abortsignal_rpc"] },
				],
			},
		}),
	],
	test: { setupFiles: ["./test/apply-migrations.ts"] },
}));
