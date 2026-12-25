// The text of a posting is a file in R2, named by its fingerprint: the same text is one file, and a file never changes.
import { sha256Hex } from "@coco/worker-kit";
import type { AppEnv } from "../lib";

const key = (hash: string) => `postings/${hash}`;

export const postingHash = (text: string): Promise<string> => sha256Hex(text);

export async function storePosting(env: AppEnv, text: string): Promise<string> {
	const hash = await postingHash(text);
	await env.FILES.put(key(hash), text, { httpMetadata: { contentType: "text/plain; charset=utf-8" } });
	return hash;
}

/** "" when there is none yet. */
export async function readPosting(env: AppEnv, hash: string | null): Promise<string> {
	if (!hash) return "";
	const file = await env.FILES.get(key(hash));
	if (!file) throw new Error(`The posting ${hash} is missing in R2`);
	return file.text();
}
