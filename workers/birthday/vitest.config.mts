import { fileURLToPath } from "node:url";
import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. The AUTH service binding (coco-auth / AuthService)
// is served by the fake Coco Auth from @coco/auth-sdk (predictable users and tokens, sessions opened for birthday),
// CALENDAR by test/fake-calendar.js.
const testDir = fileURLToPath(new URL("./test", import.meta.url));

export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				miniflare: {
					bindings: { TEST_MIGRATIONS: migrations },
					workers: [fakeAiWorker(), fakeAuthWorker({
						sessionApp: "birthday",
						apps: ["mail", "messenger", "birthday"],
						users: [
							{ id: 1, username: "owner", kind: "owner" },
							{ id: 2, username: "alice", kind: "member", apps: ["birthday"] },
							{ id: 3, username: "bob", kind: "member", apps: ["birthday"] },
							{ id: 5, username: "mallory", kind: "member", apps: [] },
						],
					}), {
						name: "coco-calendar-api",
						modules: true,
						scriptPath: `${testDir}/fake-calendar.js`,
						modulesRoot: testDir,
						compatibilityDate: "2026-12-01",
					}],
				},
			}),
		],
		test: { setupFiles: ["./test/apply-migrations.ts"] },
	};
});
