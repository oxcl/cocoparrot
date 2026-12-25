import type { AuthBinding } from "@coco/auth-sdk";
import type { CalendarServiceMethods } from "@coco/calendar-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed, plus the secret. */
export type AppEnv = Omit<Env, "AUTH" | "CALENDAR"> & {
	AUTH: AuthBinding;
	/** Missing on a server without Coco Calendar. */
	CALENDAR?: Pick<CalendarServiceMethods, "pillsChanged">;
	/** Firebase service-account JSON; unset = this server has no "fcm" push. */
	FCM_SERVICE_ACCOUNT?: string;
};

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "pills";

export const now = () => Date.now();

/** An error the caller sees: `{ error }` with this status (the shared handler in @coco/worker-kit). */
export { HttpError } from "@coco/worker-kit";
