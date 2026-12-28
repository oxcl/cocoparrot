// Which apps are on. One that is off answers nothing, does no work and is not called by the others; what it has stays.
import { APPS, isApp, type App, type CocoEnv } from "./env";

/** How long an isolate goes by what it read. */
const KNOWN_MS = 30_000;
let known: { at: number; on: Set<App> } | null = null;

export async function appsOn(env: Pick<CocoEnv, "DB">): Promise<Set<App>> {
	if (known && Date.now() - known.at < KNOWN_MS) return known.on;
	const { results } = await env.DB.prepare("SELECT app FROM coco_apps").all<{ app: string }>();
	known = { at: Date.now(), on: new Set(results.map((r) => r.app).filter(isApp)) };
	return known.on;
}

export async function turn(env: Pick<CocoEnv, "DB">, app: App, on: boolean): Promise<void> {
	const change = on ? "INSERT INTO coco_apps (app, on_since) VALUES (?1, ?2) ON CONFLICT DO NOTHING" : "DELETE FROM coco_apps WHERE app = ?1 AND ?2 > 0";
	await env.DB.prepare(change).bind(app, Date.now()).run();
	known = null;
}

/**
 * The oldest version of each phone app this server still speaks with (the number at the end of "0.1.974759"). Raised when the API an
 * older one needs goes; that app then asks for its update.
 */
export const OLDEST: Record<App | "push", number> = { ...(Object.fromEntries(APPS.map((app) => [app, 0])) as Record<App, number>), push: 0 };

/** `Coco-App: birthday/974759`, which the phone apps send with every request. Whoever doesn't say isn't refused. */
export function tooOld(header: string | null): boolean {
	const [, app, version] = header?.match(/^([a-z]+)\/(\d{1,10})$/) ?? [];
	return app !== undefined && Object.hasOwn(OLDEST, app) && Number(version) < OLDEST[app as App];
}
