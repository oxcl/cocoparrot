import type { AuthBinding } from "@coco/auth-sdk";
import type { BirthdayServiceMethods, MailAccountsMethods, PillsServiceMethods } from "@coco/calendar-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed, plus the secret. */
export type AppEnv = Omit<Env, "AUTH" | "MAIL" | "BIRTHDAY" | "PILLS"> & {
	AUTH: AuthBinding;
	// The other apps' workers: a server that an app set up itself (docs/OPEN.md) has only those the person uses.
	MAIL?: MailAccountsMethods;
	BIRTHDAY?: BirthdayServiceMethods;
	PILLS?: PillsServiceMethods;
	/** Firebase service-account JSON; unset = this server has no "fcm" push. */
	FCM_SERVICE_ACCOUNT?: string;
};

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "calendar";

export const now = () => Date.now();

/** A UUID that is always the same for the same text: rows made from something elsewhere keep their id when read again. */
export async function stableId(text: string): Promise<string> {
	const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)));
	// Version 8 is the one for ids made in a way of one's own (RFC 9562).
	hash[6] = (hash[6] & 0x0f) | 0x80;
	hash[8] = (hash[8] & 0x3f) | 0x80;
	const h = Array.from(hash.subarray(0, 16), (b) => b.toString(16).padStart(2, "0")).join("");
	return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/** An error the caller sees: `{ error }` with this status (the shared handler in @coco/worker-kit). */
export { HttpError } from "@coco/worker-kit";
