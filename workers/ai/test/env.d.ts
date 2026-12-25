declare namespace Cloudflare {
	interface Env {
		/** Set by vitest.config.mts, as the secret is in production. */
		OPENCODE_API_KEY: string;
	}
}
