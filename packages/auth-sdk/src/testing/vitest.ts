// Node-side helper for a product's vitest.config.mts: the fake Coco Auth as a Miniflare auxiliary worker.
//
//   import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
//   cloudflareTest({
//     wrangler: { configPath: "./wrangler.jsonc" },   // declares services: [{ binding: "AUTH", service: "coco-auth", entrypoint: "AuthService" }]
//     miniflare: { workers: [fakeAuthWorker()] },
//   })
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import type { FakeUser } from "./index";

export interface FakeAuthWorkerOptions {
	/** Replaces the default users. */
	users?: FakeUser[];
	/** Every app of the suite (the owner gets all). Default ["mail", "messenger"]. */
	apps?: string[];
	/**
	 * The app that test-token-<id> sessions (and logins without another app) are opened for. Sessions are app-bound
	 * (cocoAuth rejects a session of another app), so a product sets its own app here. Default: the user's first app.
	 */
	sessionApp?: string;
	/** Worker name the product's service binding points at. Default "coco-auth". */
	name?: string;
}

export const FAKE_AUTH_SCRIPT = fileURLToPath(new URL("./fake-auth-service.js", import.meta.url));

export function fakeAuthWorker(options: FakeAuthWorkerOptions = {}) {
	const bindings: Record<string, string> = {};
	if (options.users) bindings.FAKE_AUTH_USERS = JSON.stringify(options.users);
	if (options.apps) bindings.FAKE_AUTH_APPS = JSON.stringify(options.apps);
	if (options.sessionApp) bindings.FAKE_AUTH_SESSION_APP = options.sessionApp;
	return {
		name: options.name ?? "coco-auth",
		modules: true,
		scriptPath: FAKE_AUTH_SCRIPT,
		// Module names are relative to this root; without it, a product folder outside packages/auth-sdk gets a
		// "../.." module name, which workerd refuses.
		modulesRoot: dirname(FAKE_AUTH_SCRIPT),
		compatibilityDate: "2026-12-01",
		compatibilityFlags: ["nodejs_compat"],
		bindings,
	};
}
