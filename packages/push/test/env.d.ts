declare namespace Cloudflare {
	interface Env {
		PUSH_HUB: DurableObjectNamespace<import("../src/hub").PushHub>;
	}
}
