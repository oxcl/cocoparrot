import type { AuthBinding } from "@coco/auth-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC binding and the secret typed. */
export type AppEnv = Omit<Env, "AUTH"> & { AUTH: AuthBinding; SEALING_KEY: string };

/** This product's app name in Coco Auth. */
export const APP = "cloud";
