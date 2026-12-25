// Entry point for the test runtime only (see wrangler.jsonc); @coco/live itself is a library.
import { connectLive, LiveHub, type LiveEnv } from "../src/index";

export { LiveHub };


/** GET /<user>/<session>: what a product's route does once it has authenticated the request. */
export default {
	fetch(request: Request, env: LiveEnv) {
		const [, user, session] = new URL(request.url).pathname.split("/");
		return connectLive(env, request, Number(user), session);
	},
};
