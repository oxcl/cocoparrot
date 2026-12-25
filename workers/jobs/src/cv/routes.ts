import { deleteRun, idOf, made, readWrite, type Route } from "../router";
import { addResume, deleteResume, listResumes, RESUME_FIELDS, resumeFile, updateResume } from "./resumes";
import { SECTIONS } from "./selection";

const FIELDS = `headline: the title under the owner's name. introId: one of basics.intros, or null. sections: their order, of ${SECTIONS.join(", ")}. entries: [{id, title? (another title than the entry has), bullets: [ids], coursework? (names; left out: all)}], in order. skillGroups: [{id, name? (another name), items: [ids of skills]}], in order. path: its page on the owner's website, like /backend, or "" for none`;

export const resumeRoutes: Route[] = [
	{
		method: "GET",
		path: "/resumes",
		access: "any",
		tool: "read_resumes",
		guide: "The owner's resumes, the general one first. Each is a selection from the profile, by ids",
		handle: async (c) => c.json({ resumes: await listResumes(c.env) }),
	},
	{
		method: "POST",
		path: "/resumes",
		access: ["manage"],
		tool: "add_resume",
		guide: `Adds a resume. It holds only what is in the profile: entries with onCv true and bullets the owner wrote. ${FIELDS}`,
		takes: RESUME_FIELDS,
		ownerTakes: ["id"],
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return made(c, await addResume(c.env, c.var.caller, body, runId));
		},
	},
	{
		method: "PUT",
		path: "/resumes/:id",
		access: ["manage"],
		tool: "change_resume",
		guide: "Changes a resume; send only the fields that change. A list replaces the old list. The general resume and those with a path are on the owner's website, so what you change there is public within minutes",
		takes: RESUME_FIELDS,
		handle: async (c) => {
			const { body, runId } = await readWrite(c);
			return c.json(await updateResume(c.env, c.var.caller, idOf(c), body, runId));
		},
	},
	{
		method: "DELETE",
		path: "/resumes/:id",
		access: ["manage"],
		tool: "delete_resume",
		guide: "Deletes a resume, except the general one",
		handle: async (c) => {
			await deleteResume(c.env, c.var.caller, idOf(c), await deleteRun(c));
			return c.json({ ok: true });
		},
	},
	{ method: "GET", path: "/resumes/:id/cv.pdf", access: "owner", handle: (c) => resumeFile(c.env, idOf(c)) },
];
