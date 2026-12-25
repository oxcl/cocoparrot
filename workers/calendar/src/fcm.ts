import { createFcm, type Fcm } from "@coco/worker-kit";
import type { AppEnv } from "./lib";

/** The FCM sender for this deployment, or null when FCM_SERVICE_ACCOUNT isn't set or is unusable. */
export function fcmFor(env: AppEnv): Fcm | null {
	if (!env.FCM_SERVICE_ACCOUNT) return null;
	try {
		return createFcm(env.FCM_SERVICE_ACCOUNT);
	} catch (err) {
		console.error("FCM_SERVICE_ACCOUNT is not a valid service-account JSON", String(err));
		return null;
	}
}
