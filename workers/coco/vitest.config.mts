import { generateKeyPairSync, randomBytes } from "node:crypto";
import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

// The whole server as it is deployed: every app, Coco Auth and Coco AI are the real ones, nothing is faked.
const key = () => randomBytes(32).toString("base64");
const signing = { ...generateKeyPairSync("ed25519").privateKey.export({ format: "jwk" }), kid: "test", alg: "EdDSA", use: "sig" };

export default defineConfig(async () => ({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./wrangler.jsonc" },
			// Workers AI has no local copy.
			remoteBindings: false,
			miniflare: {
				bindings: {
					TEST_MIGRATIONS: await readD1Migrations("./migrations"),
					ADDRESS: "https://coco.test",
					HOSTS: "mail=mail.test",
					VERSION: "7",
					INSTALLED_BY: "script",
					AUTH_SIGNING_KEYS: JSON.stringify([signing]),
					PASSWORD_PEPPER: JSON.stringify({ current: "p", keys: { p: key() } }),
					SETUP_TOKEN: "setup",
					SEALING_KEY: key(),
					SETTINGS_KEY: key(),
					TOKEN_ENC_KEY: key(),
					SESSION_SECRET: "test",
				},
			},
		}),
	],
	test: { setupFiles: ["./test/apply-migrations.ts"] },
}));
