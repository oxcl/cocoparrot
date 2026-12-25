import type { AiBinding } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the Coco Auth RPC binding typed, plus optional secrets. */
export type AppEnv = Omit<Env, "AUTH" | "AI"> & {
	AUTH: AuthBinding;
	/** Coco AI over RPC (translation); a server set up without coco-ai has no translation. */
	AI?: AiBinding;
	/** Firebase service-account JSON; unset = phones can't use Google's push here (their own socket always works). */
	FCM_SERVICE_ACCOUNT?: string;
};

/** A phone counts as online if it talked to us this recently. */
export const ONLINE_MS = 30 * 60_000;

export function now(): number {
	return Date.now();
}

/**
 * Key used to group messages into conversations across formatting differences,
 * e.g. "+1 (555) 123-4567" and "5551234567" both become "5551234567".
 * Alphanumeric sender ids ("Google") are lower-cased.
 */
export function addressKey(address: string): string {
	const compact = address.replace(/[\s\-().]/g, "");
	if (/^\+?\d+$/.test(compact)) {
		const digits = compact.replace(/\D/g, "");
		return digits.length > 10 ? digits.slice(-10) : digits;
	}
	return compact.toLowerCase();
}

/** Whether SMS can go to `address`: a number, not a sender name such as "Google". */
export const canReceive = (address: string): boolean => /\d/.test(address) && !/\p{L}/u.test(address);

/** The part of the execution context we use (Hono's and the Workers runtime's types differ slightly). */
export interface Waiter {
	waitUntil(promise: Promise<unknown>): void;
}
