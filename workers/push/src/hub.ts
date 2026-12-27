// The phone's Durable Object, which here also knows when the phone's next alarm is due: some phones drop the alarms of an
// app they put to sleep, and a push at that time wakes it. An alarm of the object's own, so no cron has to look.
import { hubFor, PushHub as Connection } from "@coco/push";
import { APP, type AppEnv } from "./lib";
import { REACHABLE, send, type ReachablePhone } from "./send";

interface Wake {
	at: number;
	/** The phone's id in the database. */
	phone: string;
}
const WAKE = "wake";

export class PushHub extends Connection {
	/** The phone's next alarm is due then; null: none is coming. */
	async wakeAt(phone: string, at: number | null): Promise<void> {
		if (at === null) return void (await this.ctx.storage.delete(WAKE));
		await this.ctx.storage.put<Wake>(WAKE, { at, phone });
		await this.lookBy(at);
	}

	override async alarm(): Promise<void> {
		const wake = await this.ctx.storage.get<Wake>(WAKE);
		if (wake && wake.at <= Date.now()) {
			await this.ctx.storage.delete(WAKE);
			await this.#wake(wake.phone);
		}
		await super.alarm();
		if (wake && wake.at > Date.now()) await this.lookBy(wake.at);
	}

	async #wake(id: string): Promise<void> {
		const env = this.env as unknown as AppEnv;
		const phone = await env.DB.prepare(`SELECT ${REACHABLE} WHERE p.id = ?`).bind(id).first<ReachablePhone>();
		if (!phone) return;
		const data = { kind: "sync", app: APP };
		if (phone.push_transport === "socket") return void (await this.deliver(phone.session_id, data));
		await send(env, phone, data);
	}
}

export const wakeAt = (env: AppEnv, phone: string, at: number | null) => (hubFor(env, phone) as unknown as DurableObjectStub<PushHub>).wakeAt(phone, at);
