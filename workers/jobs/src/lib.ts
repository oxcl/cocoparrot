import type { AiBinding } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";
import { HttpError } from "@coco/worker-kit";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed, plus the secret. */
export type AppEnv = Omit<Env, "AUTH" | "AI" | "FILES"> & {
	AUTH: AuthBinding;
	/** Coco AI; a server of someone else's may be without it. */
	AI?: AiBinding;
	/** Documents, the photo and the PDFs of CVs. A server on Cloudflare's Free plan without a card has no R2, and none of these. */
	FILES?: R2Bucket;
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
export { HttpError };

export const NO_FILES = "This server keeps no files. Turn them on in the app, in Settings, Account and sync: it takes Cloudflare's R2 storage, which wants a card";

/** Where files are kept. Refuses on a server that keeps none. */
export function filesOf(env: AppEnv): R2Bucket {
	if (!env.FILES) throw new HttpError(409, NO_FILES);
	return env.FILES;
}
