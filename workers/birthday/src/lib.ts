import type { AuthBinding } from "@coco/auth-sdk";
import type { CalendarServiceMethods } from "@coco/calendar-sdk";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed. */
export type AppEnv = Omit<Env, "AUTH" | "CALENDAR"> & {
	AUTH: AuthBinding;
	/** Someone's own server may be without Coco Calendar: then the phone app hands its reminders over itself. */
	CALENDAR?: Pick<CalendarServiceMethods, "birthdaysChanged">;
};

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "birthday";

export const now = () => Date.now();

/** An error the caller sees: `{ error }` with this status (the shared handler in @coco/worker-kit). */
export { HttpError } from "@coco/worker-kit";
