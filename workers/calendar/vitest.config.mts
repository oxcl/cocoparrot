import { fileURLToPath } from "node:url";
import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. AUTH is the fake Coco Auth from @coco/auth-sdk (sessions
// opened for calendar); MAIL, BIRTHDAY and PILLS are test/fake-services.js.
const testDir = fileURLToPath(new URL("./test", import.meta.url));
const fakeService = (name: string) => ({
	name,
	modules: true,
	scriptPath: `${testDir}/fake-services.js`,
	modulesRoot: testDir,
	compatibilityDate: "2026-12-01",
});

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
							sessionApp: "calendar",
							apps: ["mail", "messenger", "birthday", "pills", "calendar"],
							users: [
								{ id: 1, username: "owner", kind: "owner" },
								{ id: 5, username: "mallory", kind: "member", apps: [] },
								// Tests take one each, so that they don't see each other's data.
								...Array.from({ length: 320 }, (_, i) => ({ id: 100 + i, username: `user${100 + i}`, kind: "member" as const, apps: ["calendar"] })),
							],
						}),
						fakeService("cocomail"),
						fakeService("coco-birthday-api"),
						fakeService("coco-pills-api"),
					],
				},
			}),
		],
		test: { setupFiles: ["./test/apply-migrations.ts"] },
	};
});
