import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings (D1 with every migration applied). The LLM provider is
// never called: tests replace global fetch, and a local .dev.vars must not send them to the fake one.
export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				remoteBindings: false,
				miniflare: { bindings: { TEST_MIGRATIONS: migrations, OPENCODE_API_KEY: "test-key-not-real", DEV_LLM_URL: "" } },
			}),
		],
		test: { setupFiles: ["./test/apply-migrations.ts"] },
	};
});
