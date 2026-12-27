import type { AuthBinding, Identity } from "@coco/auth-sdk";
import type { Lab } from "./lab";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed. */
export type AppEnv = Omit<Env, "AUTH" | "LAB"> & { AUTH: AuthBinding; LAB: DurableObjectNamespace<Lab> };
export type HonoEnv = { Bindings: AppEnv; Variables: { identity: Identity } };

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "assistant";
