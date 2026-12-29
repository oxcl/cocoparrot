import { generateKeyPairSync, randomBytes } from "node:crypto";
import { cloudflareTest, readD1Migrations } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

const jwk = (kid: string) => ({ ...generateKeyPairSync("ed25519").privateKey.export({ format: "jwk" }), kid, alg: "EdDSA", use: "sig" });

export default defineConfig(async () => {
	const migrations = await readD1Migrations("../coco/migrations");
	const active = jwk("test-active");
	const previous = jwk("test-previous");
	return {
		plugins: [
			cloudflareTest({
				wrangler: { configPath: "./wrangler.jsonc" },
				miniflare: {
					bindings: {
						TEST_MIGRATIONS: migrations,
						TEST_PREVIOUS_KEY: JSON.stringify(previous),
						AUTH_SIGNING_KEYS: JSON.stringify([active, previous]),
						PASSWORD_PEPPER: JSON.stringify({
							current: "p2",
							keys: { p1: randomBytes(32).toString("base64"), p2: randomBytes(32).toString("base64") },
						}),
						SETUP_TOKEN: "test-setup-token",
					},
					d1Databases: { DB: "coco-auth-test" },
				},
			}),
		],
		test: {
			include: ["test/**/*.spec.ts"],
			setupFiles: ["./test/apply-migrations.ts"],
		},
	};
});
