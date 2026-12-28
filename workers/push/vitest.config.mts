import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings; AUTH is the fake Coco Auth from @coco/auth-sdk.
export default defineConfig(async () => ({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./wrangler.jsonc" },
			miniflare: {
				bindings: { TEST_MIGRATIONS: await readD1Migrations("../coco/migrations"), SEALING_KEY: Buffer.alloc(32, 7).toString("base64") },
				workers: [
					fakeAuthWorker({
						sessionApp: "cloud",
						apps: ["cloud"],
						users: [
							{ id: 1, username: "owner", kind: "owner" },
							{ id: 2, username: "alice", kind: "member", apps: ["cloud"] },
							{ id: 5, username: "mallory", kind: "member", apps: [] },
						],
					}),
				],
			},
		}),
	],
	test: { setupFiles: ["./test/apply-migrations.ts"] },
}));
