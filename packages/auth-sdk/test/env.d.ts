// How a product types its AUTH binding on top of `wrangler types` output (which only knows "a Service").
interface Env {
	AUTH: import("../src").AuthBinding;
}
declare namespace Cloudflare {
	interface Env {
		AUTH: import("../src").AuthBinding;
	}
}
