// The AUTH binding typed as Coco Auth's RPC (wrangler types only knows "a Service"), for env.AUTH in tests.
declare namespace Cloudflare {
	interface Env {
		AI: import("@coco/ai-sdk").AiBinding;
		AUTH: import("@coco/auth-sdk").AuthBinding;
		CALENDAR: import("@coco/calendar-sdk").CalendarServiceMethods;
		/** Set by vitest.config.mts, as the secret is in production. */
		TOKEN_ENC_KEY: string;
	}
}
