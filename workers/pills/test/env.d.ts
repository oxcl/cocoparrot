// The RPC bindings, CALENDAR being the fake of vitest.config.mts; AUTH typed as Coco Auth's RPC (wrangler types only knows "a Service"), for env.AUTH in tests.
declare namespace Cloudflare {
	interface Env {
		AUTH: import("@coco/auth-sdk").AuthBinding;
		CALENDAR: { pillsChanged(userId: number): Promise<void>; told(userId: number): Promise<number> };
	}
}
