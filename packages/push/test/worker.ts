// Entry point for the test runtime only (see wrangler.jsonc); @coco/push itself is a library.
import { connectSocket, PushHub, type PushHubEnv } from "../src/index";

export { PushHub };

/** GET /<device>/<session>: what a product's socket route does once it has authenticated the phone. */
export default {
	fetch(request: Request, env: PushHubEnv) {
		const [, id, sessionId] = new URL(request.url).pathname.split("/");
		return connectSocket(env, { id, sessionId });
	},
};
