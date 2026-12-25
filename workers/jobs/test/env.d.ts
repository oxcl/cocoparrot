// The service bindings typed as their RPC (wrangler types only knows "a Service"), for env in tests.
declare namespace Cloudflare {
	interface Env {
		AUTH: import("@coco/auth-sdk").AuthBinding;
	}
}
