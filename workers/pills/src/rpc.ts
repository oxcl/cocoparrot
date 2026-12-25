// For Coco Calendar, over a service binding: it has authenticated the user and passes the id.
import { WorkerEntrypoint } from "cloudflare:workers";
import type { PillDoses, PillsServiceMethods } from "@coco/calendar-sdk";
import { APP, type AppEnv } from "./lib";
import { dosesBetween } from "./service";

/** The doses for the Pills calendar (contract: @coco/calendar-sdk). */
export class PillsService extends WorkerEntrypoint<AppEnv> implements PillsServiceMethods {
	async doses(userId: number, from: number, to: number): Promise<PillDoses | null> {
		const [user] = await this.env.AUTH.getUsers([userId]);
		if (!user || user.disabled || !user.apps.includes(APP)) return null;
		return dosesBetween(this.env, userId, from, to);
	}
}
