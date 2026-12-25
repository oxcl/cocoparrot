import { isServiceError } from "@coco/calendar-sdk";
import type { AppEnv } from "../lib";
import { google } from "./google";
import { microsoft } from "./microsoft";
import { ProviderError, type Call, type Json, type Provider } from "./types";

export const PROVIDERS: Record<string, Provider> = { google, microsoft };

/** Calls to one account's calendar API, through Coco Mail. */
export const callsTo =
	(env: AppEnv, userId: number, accountId: number): Call =>
	async (request) => {
		if (!env.MAIL) throw new ProviderError(503, "Coco Mail is not on this server", true);
		const answer = await env.MAIL.calendarRequest(userId, accountId, request);
		if (isServiceError(answer)) throw new ProviderError(answer.status, answer.error, true);
		if (answer.status >= 200 && answer.status < 300) return answer.body;
		// Google's reason ("rateLimitExceeded") or Graph's code ("SyncStateNotFound"): never the event's content.
		const error = (answer.body as Json | null)?.error;
		throw new ProviderError(answer.status, String(error?.errors?.[0]?.reason ?? error?.code ?? answer.status).slice(0, 100), false);
	};
