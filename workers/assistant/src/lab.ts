import { DurableObject } from "cloudflare:workers";
import type { AppEnv } from "./lib";

/** What the lab keeps of one user: their OpenRouter key. */
export class Lab extends DurableObject<AppEnv> {
	key(): Promise<string | undefined> {
		return this.ctx.storage.get<string>("openrouter");
	}
	async setKey(key: string): Promise<void> {
		await this.ctx.storage.put("openrouter", key);
	}
	async removeKey(): Promise<void> {
		await this.ctx.storage.delete("openrouter");
	}
}
