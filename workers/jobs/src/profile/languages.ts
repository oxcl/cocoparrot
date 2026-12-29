import type { Caller } from "../caller";
import { add, edit, once, remove } from "../change";
import { insert } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { deleted, plain, type Fields, type Target } from "../target";
import { oneOf, requiredText } from "../validation";
import { requestedId, usedId } from "./ids";

const LEVELS = ["A1", "A2", "B1", "B2", "C1", "C2", "native"] as const;

export interface Language {
	id: string;
	language: string;
	level: (typeof LEVELS)[number];
}

export const languageTarget: Target = {
	type: "language",
	table: "jobs_languages",
	fields: { language: plain("language"), level: plain("level"), deleted },
	stamped: false,
};

export async function listLanguages(env: AppEnv): Promise<Language[]> {
	return (await env.DB.prepare("SELECT id, language, level FROM jobs_languages WHERE deleted_at IS NULL ORDER BY created_at, id").all<Language>()).results;
}

const find = (env: AppEnv, id: string) => env.DB.prepare("SELECT id, language, level FROM jobs_languages WHERE id = ? AND deleted_at IS NULL").bind(id).first<Language>();

async function getLanguage(env: AppEnv, id: string): Promise<Language> {
	const l = await find(env, id);
	if (!l) throw new HttpError(404, "No such language");
	return l;
}

const nameOf = (v: unknown) => requiredText(v, "language", 60);
const levelOf = (v: unknown) => oneOf(v, "level", LEVELS);

export function addLanguage(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: Language; created: boolean }> {
	const id = requestedId(caller, body.id);
	const fields = { language: nameOf(body.language), level: levelOf(body.level) };
	return once(
		() => usedId(env, "jobs_languages", id, () => find(env, id)),
		async () => {
			await add(env, caller, languageTarget, id, insert(env, "jobs_languages", { id, ...fields, created_at: now() }), fields, { summary: `Added the language ${fields.language}`, runId });
			return { id, ...fields };
		},
	);
}

export async function updateLanguage(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Language> {
	const from = await getLanguage(env, id);
	const to: Fields = {};
	if (body.language !== undefined) to.language = nameOf(body.language);
	if (body.level !== undefined) to.level = levelOf(body.level);
	await edit(env, caller, languageTarget, id, { ...from }, to, { summary: `Changed the language ${from.language}`, runId });
	return getLanguage(env, id);
}

export async function deleteLanguage(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	const { language, level } = await getLanguage(env, id);
	await remove(env, caller, languageTarget, id, { language, level }, { summary: `Deleted the language ${language}`, runId });
}
