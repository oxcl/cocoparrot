import { DurableObject } from "cloudflare:workers";
import { SERVICES, type Keys, type Service } from "./hear";
import type { AppEnv } from "./lib";

/** What the lab keeps of one user: their keys, each under the name of its service. */
export class Lab extends DurableObject<AppEnv> {
	async keys(): Promise<Keys> {
		return Object.fromEntries(await this.ctx.storage.get<string>([...SERVICES]));
	}
	async setKey(service: Service, key: string): Promise<void> {
		await this.ctx.storage.put(service, key);
	}
	async removeKey(service: Service): Promise<void> {
		await this.ctx.storage.delete(service);
	}
}
