// Which apps are on, and what the owner set for the whole server. An app that is off answers nothing, does no work and is not called by
// the others; what it has stays.
import { decryptString, encryptString } from "@coco/worker-kit";
import { APPS, isApp, type App, type CocoEnv } from "./env";

/** The settings of Coco AI (workers/ai: AI_URL, VOICE_KEY…), by name. */
export type AiSettings = Record<string, string>;

export interface Known {
	on: ReadonlySet<App>;
	ai: AiSettings;
}

type Bound = Pick<CocoEnv, "DB" | "SETTINGS_KEY">;

/** How long an isolate goes by what it read. */
const KNOWN_MS = 30_000;
let last: { at: number; known: Known } | null = null;

export async function knownOf(env: Bound): Promise<Known> {
	if (last && Date.now() - last.at < KNOWN_MS) return last.known;
	const [apps, settings] = await env.DB.batch<{ app: string; value: string }>([env.DB.prepare("SELECT app FROM coco_apps"), env.DB.prepare("SELECT value FROM coco_settings WHERE name = 'ai'")]);
	const ai = settings.results[0] ? (JSON.parse(await decryptString(env.SETTINGS_KEY, settings.results[0].value)) as AiSettings) : {};
	last = { at: Date.now(), known: { on: new Set(apps.results.map((r) => r.app).filter(isApp)), ai } };
	return last.known;
}

/** The same without asking the database, for what can't wait: before anything was read, every app counts as on. */
export const lastKnown = (): Known => last?.known ?? { on: new Set(APPS), ai: {} };

export async function turn(env: Bound, app: App, on: boolean): Promise<void> {
	const change = on ? "INSERT INTO coco_apps (app, on_since) VALUES (?1, ?2) ON CONFLICT DO NOTHING" : "DELETE FROM coco_apps WHERE app = ?1 AND ?2 > 0";
	await env.DB.prepare(change).bind(app, Date.now()).run();
	last = null;
}

/** There are keys among them, so they are kept encrypted. */
export async function saveAi(env: Bound, ai: AiSettings): Promise<void> {
	await env.DB.prepare("INSERT INTO coco_settings (name, value) VALUES ('ai', ?) ON CONFLICT (name) DO UPDATE SET value = excluded.value")
		.bind(await encryptString(env.SETTINGS_KEY, JSON.stringify(ai)))
		.run();
	last = null;
}

/**
 * The oldest version of each phone app this server still speaks with (the number at the end of "0.1.974759"). Raised when the API an
 * older one needs goes; that app then asks for its update.
 */
export const OLDEST: Record<App | "cloud", number> = { ...(Object.fromEntries(APPS.map((app) => [app, 0])) as Record<App, number>), cloud: 0 };

/** `Coco-App: birthday/974759`, which the phone apps send with every request. Whoever doesn't say isn't refused. */
export function tooOld(header: string | null): boolean {
	const [, app, version] = header?.match(/^([a-z]+)\/(\d{1,10})$/) ?? [];
	return app !== undefined && Object.hasOwn(OLDEST, app) && Number(version) < OLDEST[app as App];
}
