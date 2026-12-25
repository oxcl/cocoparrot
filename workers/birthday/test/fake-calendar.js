// Coco Calendar as far as the birthday worker calls it.
import { WorkerEntrypoint } from "cloudflare:workers";

let told = [];

export class CalendarService extends WorkerEntrypoint {
	async birthdaysChanged(user) {
		told.push(user);
	}

	// For the tests.
	async takeTold() {
		const all = told;
		told = [];
		return all;
	}
}

export default { fetch: () => new Response("only RPC", { status: 404 }) };
