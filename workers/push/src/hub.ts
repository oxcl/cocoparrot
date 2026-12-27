// The phone's Durable Object, which here also knows when the phone's next alarm is due: some phones drop the alarms of an
// app they put to sleep, and a push at that time wakes it. An alarm of the object's own, so no cron has to look.
import { deliver, hubFor, PushHub as Connection } from "@coco/push";
import { APP, sender, type AppEnv } from "./lib";
import type { Phone } from "./phones";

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
		const phone = await env.DB.prepare(
			`SELECT p.id, p.session_id, p.push_transport, p.push_token, f.sealed_key FROM phones p
			 LEFT JOIN firebase f ON f.user_id = p.user_id AND p.push_transport = 'fcm' WHERE p.id = ?`,
		)
			.bind(id)
			.first<Phone & { sealed_key: string | null }>();
		if (!phone) return;
		const data = { kind: "sync", app: APP };
		if (phone.push_transport === "socket") return void (await this.deliver(phone.session_id, data));
		await deliver(await sender(env, phone.sealed_key), [{ id, sessionId: phone.session_id, transport: phone.push_transport, token: phone.push_token }], data);
	}
}

export const wakeAt = (env: AppEnv, phone: string, at: number | null) => (hubFor(env, phone) as unknown as DurableObjectStub<PushHub>).wakeAt(phone, at);
