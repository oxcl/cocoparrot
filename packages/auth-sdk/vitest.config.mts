import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";
// Imported by package name, exactly as a product's vitest config would.
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";

export default defineConfig({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./test/wrangler.jsonc" },
			miniflare: { workers: [fakeAuthWorker()] },
		}),
	],
	test: { include: ["test/**/*.spec.ts"] },
});
