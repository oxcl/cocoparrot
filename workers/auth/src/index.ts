// Coco Auth worker: the public HTTP API + owner console (assets), and the AuthService RPC entrypoint for products.
import { app } from "./http";
import { AuthCore } from "./service";

export { AuthService } from "./rpc";

export default {
	fetch: app.fetch,
	async scheduled(_controller, env, ctx) {
		ctx.waitUntil(new AuthCore(env).cleanup());
	},
} satisfies ExportedHandler<Env>;
