// The AUTH binding typed as Coco Auth's RPC (wrangler types only knows "a Service"), for env.AUTH in tests.
declare namespace Cloudflare {
	interface Env {
		AUTH: import("@coco/auth-sdk").AuthBinding;
	}
}
