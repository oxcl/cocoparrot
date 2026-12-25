import type { AuthBinding } from "@coco/auth-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC binding typed. */
export type AppEnv = Omit<Env, "AUTH"> & { AUTH: AuthBinding };

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "dialer";
/** What people call it. */
export const APP_NAME = "Coco Dialer";

export const now = () => Date.now();

/** An error the caller sees: `{ error }` with this status (the shared handler in @coco/worker-kit). */
export { HttpError } from "@coco/worker-kit";
