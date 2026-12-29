import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. The AUTH service binding (coco-auth / AuthService)
// is served by the fake Coco Auth from @coco/auth-sdk (predictable users and tokens, sessions opened for dialer).
export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				miniflare: {
					bindings: { TEST_MIGRATIONS: migrations },
					workers: [fakeAiWorker(), fakeAuthWorker({
						sessionApp: "dialer",
						apps: ["mail", "messenger", "dialer"],
						users: [
							{ id: 1, username: "owner", kind: "owner" },
							{ id: 2, username: "alice", kind: "member", apps: ["dialer"] },
							{ id: 3, username: "bob", kind: "member", apps: ["dialer"] },
							{ id: 5, username: "mallory", kind: "member", apps: [] },
						],
					})],
				},
			}),
		],
		test: { setupFiles: ["./test/apply-migrations.ts"] },
	};
});
