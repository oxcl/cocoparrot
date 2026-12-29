// Documents of an entry (contracts, certificates): the file in R2, its row in D1. Files are the owner's alone.
import type { Caller } from "../caller";
import { add, once, remove } from "../change";
import { insert } from "../db";
import { disposition, filesOf, HttpError, newId, now, type AppEnv } from "../lib";
import { deleted, plain, type Target } from "../target";
import { requiredText } from "../validation";
import { entryExists, partExists } from "../visible";
import { getEntry } from "./entries";
import { entryTitle } from "./entry-data";
import { requestedId, usedId } from "./ids";
import { parentIsThere } from "./parent";

export const DOCUMENT_MAX = 20 * 1024 * 1024;

export interface Document {
	id: string;
	entryId: string;
	name: string;
	mime: string;
	size: number;
	createdAt: number;
}

/** Deleting leaves the file in R2, so that undo has something to bring back. */
export const documentTarget: Target = {
	type: "document",
	table: "jobs_documents",
	fields: { name: plain("name"), deleted },
	stamped: false,
	mayRestore: parentIsThere("jobs_documents"),
};

interface DocumentRow {
	id: string;
	entry_id: string;
	name: string;
	mime: string;
	size: number;
	r2_key: string;
	created_at: number;
}
const COLUMNS = "id, entry_id, name, mime, size, r2_key, created_at";
const toDocument = (r: DocumentRow): Document => ({ id: r.id, entryId: r.entry_id, name: r.name, mime: r.mime, size: r.size, createdAt: r.created_at });

export async function listDocuments(env: AppEnv, entryId: string): Promise<Document[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_documents WHERE entry_id = ? AND ${partExists("jobs_documents")} ORDER BY created_at, id`)
		.bind(entryId)
		.all<DocumentRow>();
	return results.map(toDocument);
}

const find = (env: AppEnv, id: string) =>
	env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_documents WHERE id = ? AND ${partExists("jobs_documents")}`).bind(id).first<DocumentRow>();

async function getRow(env: AppEnv, id: string): Promise<DocumentRow> {
	const row = await find(env, id);
	if (!row) throw new HttpError(404, "No such document");
	return row;
}

/** A file name without folders and control characters. */
const readName = (v: unknown) =>
	requiredText(v, "name", 200)
		.replace(/[\u0000-\u001f\u007f]/g, "")
		.replace(/^.*[/\\]/, "") || "document";

const readMime = (v: string | undefined) => {
	const mime = (v ?? "").split(";")[0].trim().toLowerCase();
	return /^[a-z0-9.+-]+\/[a-z0-9.+-]+$/.test(mime) ? mime : "application/octet-stream";
};

export async function addDocument(
	env: AppEnv,
	caller: Caller,
	entryId: string,
	file: { id?: string; name?: string; mime?: string; bytes: () => Promise<ArrayBuffer> },
): Promise<{ value: Document; created: boolean }> {
	const files = filesOf(env);
	const id = requestedId(caller, file.id);
	const name = readName(file.name);
	const mime = readMime(file.mime);
	const entry = await getEntry(env, caller, entryId);
	return once(
		() =>
			usedId(env, "jobs_documents", id, async () => {
				const row = await find(env, id);
				return row && toDocument(row);
			}),
		async () => {
			const bytes = await file.bytes();
			const at = now();
			// A key of its own, not the document's id: a retry at the same moment must not touch the file of the other.
			const key = `documents/${newId()}`;
			await files.put(key, bytes, { httpMetadata: { contentType: mime } });
			const row = { id, entry_id: entry.id, name, mime, size: bytes.byteLength, r2_key: key, created_at: at };
			try {
				await add(env, caller, documentTarget, id, insert(env, "jobs_documents", row, entryExists(), entry.id), { name }, { summary: `Added the document ${name} to ${entryTitle(entry.type, entry.data)}` });
			} catch (err) {
				await files.delete(key);
				throw err;
			}
			return toDocument(row);
		},
	);
}

/** The file, always as a download: a browser must never run what somebody uploaded. */
export async function documentFile(env: AppEnv, caller: Caller, id: string): Promise<Response> {
	const row = await getRow(env, id);
	const file = await env.FILES?.get(row.r2_key);
	if (!file) throw new HttpError(404, "The file of this document is missing");
	return new Response(file.body, {
		headers: {
			"Content-Type": row.mime,
			"Content-Length": String(row.size),
			"Content-Disposition": disposition("attachment", row.name),
		},
	});
}

export async function deleteDocument(env: AppEnv, caller: Caller, id: string): Promise<void> {
	const { name } = await getRow(env, id);
	await remove(env, caller, documentTarget, id, { name }, { summary: `Deleted the document ${name}` });
}
