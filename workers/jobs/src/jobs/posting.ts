// The text of a posting, named by its fingerprint: the same text is there once, and a text never changes.
import { sha256Hex } from "@coco/worker-kit";
import type { AppEnv } from "../lib";

export const postingHash = (text: string): Promise<string> => sha256Hex(text);

const keep = (env: AppEnv, hash: string, text: string) =>
	env.DB.prepare("INSERT INTO jobs_postings (hash, text) VALUES (?, ?) ON CONFLICT (hash) DO UPDATE SET text = excluded.text WHERE jobs_postings.text IS NULL").bind(hash, text).run();

export async function storePosting(env: AppEnv, text: string): Promise<string> {
	const hash = await postingHash(text);
	await keep(env, hash, text);
	return hash;
}

/** "" when there is none yet. */
export async function readPosting(env: AppEnv, hash: string | null): Promise<string> {
	if (!hash) return "";
	return (await env.DB.prepare("SELECT text FROM jobs_postings WHERE hash = ?").bind(hash).first<string | null>("text")) ?? fromR2(env, hash);
}

/** Until migration 0014 the texts were files. The file stays where it is. */
async function fromR2(env: AppEnv, hash: string): Promise<string> {
	const file = await env.FILES?.get(`postings/${hash}`);
	if (!file) throw new Error(`The posting ${hash} is missing`);
	const text = await file.text();
	await keep(env, hash, text);
	return text;
}

/** Brings the texts that are still files into the database, some at a time. */
export async function movePostings(env: AppEnv): Promise<void> {
	const { results } = await env.DB.prepare("SELECT hash FROM jobs_postings WHERE text IS NULL LIMIT 40").all<{ hash: string }>();
	for (const { hash } of results) await fromR2(env, hash).catch((err) => console.error("posting not moved", String(err)));
}
