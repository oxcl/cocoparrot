import { DurableObject } from "cloudflare:workers";
import { ChatGpt } from "./chatgpt";
import { callGptLive, type Call } from "./gptlive";
import { notConnected, SERVICES, type Keys, type Login, type Service } from "./services";
import type { AppEnv } from "./lib";

/** What the lab keeps of one user: their keys, each under the name of its service, and their ChatGPT login. */
export class Lab extends DurableObject<AppEnv> {
	readonly #chatgpt = new ChatGpt(this.ctx.storage);
	/** The one that is running with GPT Live: a new one takes its place. */
	#call: ReturnType<typeof callGptLive> | undefined;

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

	/** Calls GPT Live, or gives nothing back if ChatGPT must be connected first. The stream: src/gptlive.ts. */
	async callGptLive(call: Omit<Call, "login">): Promise<ReadableStream<Uint8Array> | undefined> {
		const headers = await this.#chatgpt.headers();
		if (!headers) return undefined;
		const login: Login = { headers, renew: async () => (await this.#chatgpt.headers(login.headers.authorization)) ?? notConnected() };
		this.#call?.end();
		this.#call = callGptLive(this.env, { ...call, login });
		return this.#call.stream;
	}
	heard(text: string): void {
		this.#call?.heard(text);
	}
}
