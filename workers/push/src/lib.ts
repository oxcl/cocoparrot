import type { AuthBinding } from "@coco/auth-sdk";
import type { PushEnv } from "@coco/push";
import { decryptString } from "@coco/worker-kit";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC binding and the secret typed. */
export type AppEnv = Omit<Env, "AUTH"> & { AUTH: AuthBinding; SEALING_KEY: string };

/** This product's app name in Coco Auth. */
export const APP = "push";

/** What @coco/push sends with: the phones' own connections, and Google with the person's Firebase key if they brought one. */
export const sender = async (env: AppEnv, sealedKey: string | null | undefined): Promise<PushEnv> => ({
	PUSH_HUB: env.PUSH_HUB,
	FCM_SERVICE_ACCOUNT: sealedKey ? await decryptString(env.SEALING_KEY, sealedKey) : undefined,
});
