import { fileURLToPath } from "node:url";
import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

/** Coco Calendar as mail sees it: test/fake-calendar.js. */
const fakeCalendarWorker = {
	name: "coco-calendar-api",
	modules: true,
	scriptPath: "./test/fake-calendar.js",
	compatibilityDate: "2026-12-01",
};

const file = (path: string) => fileURLToPath(new URL(path, import.meta.url));

// Two sets of tests. "worker" runs inside workerd with the real wrangler.jsonc bindings (D1 with every migration applied,
// R2, the Hub Durable Object, …), the same setup as workers/messenger; AUTH is the fake Coco Auth from @coco/auth-sdk.
// "web-app" runs the modules of public/ in a DOM against a fake server.
export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		test: {
			projects: [
				{
					plugins: [
						cloudflareTest({
							wrangler: { configPath: "./wrangler.jsonc" },
							miniflare: {
								// Production runs on compatibility_date 2025-01-01, where node:inspector (imported by vitest itself)
								// is not available yet; this test-only flag provides it. Everything else matches wrangler.jsonc.
								compatibilityFlags: ["nodejs_compat", "enable_nodejs_inspector_module"],
								bindings: {
									TEST_MIGRATIONS: migrations,
									SESSION_SECRET: "test-session-secret",
									TOKEN_ENC_KEY: "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
									GOOGLE_CLIENT_SECRET: "test",
								},
								workers: [fakeAuthWorker({ sessionApp: "mail" }), fakeAiWorker(), fakeCalendarWorker],
							},
						}),
					],
					test: { name: "worker", include: ["test/*.test.ts"], setupFiles: ["./test/apply-migrations.ts"] },
				},
				{
					// public/ holds the modules under test here, not files to copy.
					publicDir: false,
					// The paths the pages import by, as public/ serves them.
					resolve: {
						alias: {
							"/translate/translate.js": file("../../packages/ai-sdk/web/translate.js"),
							"/calendar.js": file("../../packages/calendar/web/calendar.js"),
						},
					},
					test: { name: "web-app", include: ["test/web-app/*.test.js"], environment: "happy-dom" },
				},
			],
		},
	};
});
