import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. The AUTH service binding (coco-auth / AuthService)
// is served by the fake Coco Auth from @coco/auth-sdk (predictable users and tokens, sessions opened for jobs).
export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				miniflare: {
					bindings: { TEST_MIGRATIONS: migrations },
					workers: [
						fakeAiWorker(),
						fakeAuthWorker({
							sessionApp: "jobs",
							apps: ["mail", "messenger", "jobs"],
							users: [
								{ id: 1, username: "owner", kind: "owner" },
								{ id: 2, username: "alice", kind: "member", apps: ["jobs"] },
								{ id: 4, username: "robot", kind: "agent", apps: ["jobs"] },
								{ id: 3, username: "careful", kind: "owner", mfa: true },
								{ id: 5, username: "mallory", kind: "member", apps: [] },
							],
						}),
					],
				},
			}),
		],
		// Making CV PDFs is work: with every file at once on a few cores the default 5 seconds can be too short.
		test: { setupFiles: ["./test/apply-migrations.ts"], testTimeout: 20_000 },
	};
});
