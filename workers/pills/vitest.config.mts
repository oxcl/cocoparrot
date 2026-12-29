import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

// Tests run inside workerd with the real wrangler.jsonc bindings. The AUTH service binding (coco-auth / AuthService)
// is served by the fake Coco Auth from @coco/auth-sdk (predictable users and tokens, sessions opened for pills).
export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				miniflare: {
					bindings: { TEST_MIGRATIONS: migrations },
					workers: [{
						// Coco Calendar, which only has to be told.
						name: "coco-calendar-api",
						modules: true,
						script: `import { WorkerEntrypoint } from "cloudflare:workers";
							const told = new Map();
							export class CalendarService extends WorkerEntrypoint {
								async pillsChanged(user) { told.set(user, (told.get(user) ?? 0) + 1); }
								async told(user) { return told.get(user) ?? 0; }
							}`,
						compatibilityDate: "2026-12-01",
					}, fakeAuthWorker({
						sessionApp: "pills",
						apps: ["mail", "messenger", "birthday", "pills"],
						users: [
							{ id: 1, username: "owner", kind: "owner" },
							{ id: 2, username: "alice", kind: "member", apps: ["pills"] },
							{ id: 5, username: "mallory", kind: "member", apps: [] },
						],
					})],
				},
			}),
		],
		test: { setupFiles: ["./test/apply-migrations.ts"] },
	};
});
