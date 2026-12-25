declare namespace Cloudflare {
	interface Env {
		LIVE_HUB: DurableObjectNamespace<import("../src/index").LiveHub>;
		AUTH: import("../src/index").LiveEnv["AUTH"];
	}
}
