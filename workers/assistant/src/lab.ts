import { DurableObject } from "cloudflare:workers";
import { ChatGpt } from "./chatgpt";
import { SERVICES, type Keys, type Service } from "./services";
import type { AppEnv } from "./lib";

/** What the lab keeps of one user: their keys, each under the name of its service, and their ChatGPT login. */
export class Lab extends DurableObject<AppEnv> {
	readonly #chatgpt = new ChatGpt(this.ctx.storage);

	async keys(): Promise<Keys> {
		return Object.fromEntries(await this.ctx.storage.get<string>([...SERVICES]));
	}
	async setKey(service: Service, key: string): Promise<void> {
		await this.ctx.storage.put(service, key);
	}
	async removeKey(service: Service): Promise<void> {
		await this.ctx.storage.delete(service);
	}

	connected() {
		return this.#chatgpt.connected();
	}
	startLogin() {
		return this.#chatgpt.connect();
	}
	pollLogin() {
		return this.#chatgpt.poll();
	}
	disconnect() {
		return this.#chatgpt.disconnect();
	}
	login(refused?: string) {
		return this.#chatgpt.headers(refused);
	}
}
