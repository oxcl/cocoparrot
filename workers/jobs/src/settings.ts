import type { Caller } from "./caller";
import { edit } from "./change";
import { emailToAnswers } from "./jobs/answers";
import { HttpError, type AppEnv } from "./lib";
import { flag, plain, type Fields, type Target } from "./target";
import { text, url, yesNo } from "./validation";

export const SETTINGS_FIELDS = ["websiteUrl", "mailDomain", "guideText", "cocoWorks"] as const;

export interface Settings {
	/** The homepage CVs link to; "" for none. */
	websiteUrl: string;
	/** The domain of the addresses of applications (cv/names.ts); "" while they have none of their own. */
	mailDomain: string;
	/** The owner's own words, added to the agents' guide. */
	guideText: string;
	/** Coco judges, researches and writes by itself (work/engine.ts). */
	cocoWorks: boolean;
}

export const settingsTarget: Target = {
	type: "settings",
	table: "jobs_settings",
	fields: { websiteUrl: plain("website_url"), mailDomain: plain("mail_domain"), guideText: plain("guide_text"), cocoWorks: flag("coco_works") },
	stamped: false,
	effects: (env, _, changed) => ("mailDomain" in changed ? [emailToAnswers(env)] : []),
};

export async function getSettings(env: AppEnv): Promise<Settings> {
	const row = await env.DB.prepare("SELECT website_url AS websiteUrl, mail_domain AS mailDomain, guide_text AS guideText, coco_works AS cocoWorks FROM jobs_settings WHERE id = 1").first<Omit<Settings, "cocoWorks"> & { cocoWorks: number }>();
	return { ...row!, cocoWorks: row!.cocoWorks === 1 };
}

function domain(v: unknown): string {
	const d = text(v, "mailDomain", 200).replace(/^@/, "").toLowerCase();
	if (d && !/^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$/.test(d)) throw new HttpError(400, "mailDomain must be a domain like example.com");
	return d;
}

export async function updateSettings(env: AppEnv, caller: Caller, body: Fields): Promise<Settings> {
	const to: Fields = {};
	if (body.websiteUrl !== undefined) to.websiteUrl = text(body.websiteUrl, "websiteUrl", 2000) && url(body.websiteUrl, "websiteUrl");
	if (body.mailDomain !== undefined) to.mailDomain = domain(body.mailDomain);
	if (body.guideText !== undefined) to.guideText = text(body.guideText, "guideText", 20_000);
	if (body.cocoWorks !== undefined) {
		to.cocoWorks = yesNo(body.cocoWorks, "cocoWorks");
		if (to.cocoWorks && !env.AI) throw new HttpError(409, "This server has no Coco AI. Set up an AI in Coco Cloud first");
	}
	await edit(env, caller, settingsTarget, "1", { ...(await getSettings(env)) }, to, { summary: "Changed the settings" });
	return getSettings(env);
}
