import { deleteRun, idOf, made, readBytes, readWrite, type Route } from "../router";
import { OWNER_ONLY_DATA, OWNER_WRITTEN_DATA } from "../visible";
import { BASICS_FIELDS, updateBasics } from "./basics";
import { addBullet, deleteBullet, updateBullet } from "./bullets";
import { addDocument, deleteDocument, documentFile, DOCUMENT_MAX } from "./documents";
import { addEntry, deleteEntry, getEntry, updateEntry, withDetails } from "./entries";
import { dataFields, ENTRY_TYPES } from "./entry-data";
import { addLanguage, deleteLanguage, updateLanguage } from "./languages";
import { addMaterial, deleteMaterial, updateMaterial } from "./material";
import { getProfile } from "./overview";
import { PHOTO_MAX, photoFile, removePhoto, setPhoto } from "./photo";

/** For the guide: the fields of each type that agents may set. */
const DATA_BY_TYPE = ENTRY_TYPES.map((type) => `${type}: ${dataFields(type).filter((name) => !([...OWNER_ONLY_DATA, ...OWNER_WRITTEN_DATA] as string[]).includes(name)).join(", ")}`).join("; ");

export const profileRoutes: Route[] = [
	{
		method: "GET",
		path: "/profile",
		access: "any",
		tool: "read_profile",
		guide: "All that is known about the owner: basics, entries with their material and bullets, and general material",
		handle: async (c) => c.json(await getProfile(c.env, c.var.caller)),
	},
	{
		method: "PUT",
		path: "/profile/basics",
		access: ["manage"],
		tool: "change_basics",
		guide: "Changes basics; send only the fields that change. links: [{label, url}] and skillGroups: [{id?, name, items: [{id?, name, icon?}]}] replace the whole list; keep the ids of what stays, because resumes name skills by them. icon is a name from simpleicons.org",
		takes: BASICS_FIELDS.filter((f) => f !== "intros"),
		ownerTakes: ["intros"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateBasics(c.env, c.var.caller, body, runId));
		},
	},

	{ method: "GET", path: "/profile/photo", access: "owner", handle: (c) => photoFile(c.env) },
	{ method: "PUT", path: "/profile/photo", access: "owner", handle: async (c) => c.json(await setPhoto(c.env, c.var.caller, await readBytes(c, PHOTO_MAX, "The photo"))) },
	{
		method: "DELETE",
		path: "/profile/photo",
		access: "owner",
		handle: async (c) => {
			await removePhoto(c.env, c.var.caller);
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/profile/languages",
		access: ["manage"],
		tool: "add_language",
		guide: "Adds a language. level: A1, A2, B1, B2, C1, C2 or native",
		takes: ["language", "level"],
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addLanguage(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "PUT",
		path: "/profile/languages/:id",
		access: ["manage"],
		tool: "change_language",
		guide: "Changes a language",
		takes: ["language", "level"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateLanguage(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/profile/languages/:id",
		access: ["manage"],
		tool: "delete_language",
		guide: "Deletes a language",
		handle: async (c) => {
			await deleteLanguage(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/profile/entries",
		access: ["manage"],
		tool: "add_entry",
		guide: `Adds an entry. onCv: true, or false when it says something the owner wouldn't put on a CV; from then on the owner decides that. data by type: ${DATA_BY_TYPE}`,
		takes: ["type", "onCv", "data"],
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addEntry(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "GET",
		path: "/profile/entries/:id",
		access: ["manage"],
		tool: "read_entry",
		guide: "One entry with its material and bullets",
		handle: async (c) => c.json(await withDetails(c.env, c.var.caller, await getEntry(c.env, c.var.caller, idOf(c)))),
	},
	{
		method: "PUT",
		path: "/profile/entries/:id",
		access: ["manage"],
		tool: "change_entry",
		guide: "Changes an entry. data replaces the old data as a whole: a field left out is cleared, except summary, which only the owner writes",
		takes: ["data"],
		ownerTakes: ["onCv"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateEntry(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/profile/entries/:id",
		access: ["manage"],
		tool: "delete_entry",
		guide: "Deletes an entry that holds no material, documents or bullets by the owner",
		handle: async (c) => {
			await deleteEntry(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/profile/material",
		access: ["work", "manage"],
		tool: "add_material",
		guide: "Adds material: facts about an entry, or about the owner in general (entryId null). source: {repository?, commit?, link?}. You can add to material but never change it; the same text again adds nothing",
		takes: ["entryId", "text", "source"],
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addMaterial(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "PUT",
		path: "/profile/material/:id",
		access: "owner",
		takes: ["text", "entryId"],
		handle: async (c) => c.json(await updateMaterial(c.env, c.var.caller, idOf(c), (await readWrite(c)).body)),
	},
	{
		method: "DELETE",
		path: "/profile/material/:id",
		access: "owner",
		handle: async (c) => {
			await deleteMaterial(c.env, c.var.caller, idOf(c));
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/profile/bullets",
		access: ["manage"],
		tool: "add_bullet",
		guide: "Drafts a bullet for an entry. sources: ids of the material it rests on (this entry's or general), at least one",
		takes: ["entryId", "text", "skills", "angle", "sources"],
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addBullet(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "PUT",
		path: "/profile/bullets/:id",
		access: ["manage"],
		tool: "change_bullet",
		guide: "Changes a bullet, unless the owner wrote it",
		takes: ["text", "skills", "angle"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateBullet(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/profile/bullets/:id",
		access: ["manage"],
		tool: "delete_bullet",
		guide: "Deletes a bullet, unless the owner wrote it",
		handle: async (c) => {
			await deleteBullet(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},

	{
		method: "POST",
		path: "/profile/entries/:id/documents",
		access: "owner",
		handle: async (c) => {
			const file = { id: c.req.query("id"), name: c.req.query("name"), mime: c.req.header("content-type"), bytes: () => readBytes(c, DOCUMENT_MAX, "The file") };
			return made(c, await addDocument(c.env, c.var.caller, idOf(c), file));
		},
	},
	{ method: "GET", path: "/profile/documents/:id", access: "owner", handle: (c) => documentFile(c.env, c.var.caller, idOf(c)) },
	{
		method: "DELETE",
		path: "/profile/documents/:id",
		access: "owner",
		handle: async (c) => {
			await deleteDocument(c.env, c.var.caller, idOf(c));
			return c.json({ ok: true });
		},
	},
];
