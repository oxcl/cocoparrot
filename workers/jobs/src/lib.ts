import type { AiBinding } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed, plus the secret. */
export type AppEnv = Omit<Env, "AUTH" | "AI"> & {
	AUTH: AuthBinding;
	/** Coco AI; a server of someone else's may be without it. */
	AI?: AiBinding;
	/** Firebase service-account JSON; unset = phones can't use Google's push here (their own socket always works). */
	FCM_SERVICE_ACCOUNT?: string;
};

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "jobs";

export const now = () => Date.now();
export const newId = () => crypto.randomUUID();

/** A Content-Disposition with a file name in any script. */
export function disposition(how: "attachment" | "inline", name: string): string {
	const ascii = name.replace(/[^\x20-\x7e]|["\\%]/g, "_");
	const encoded = encodeURIComponent(name).replace(/['()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
	return `${how}; filename="${ascii}"; filename*=UTF-8''${encoded}`;
}

/** An error the caller sees: `{ error }` with this status (the shared handler in @coco/worker-kit). */
export { HttpError } from "@coco/worker-kit";
