// Companies are made by the jobs that name them. Research and contacts belong to the company, not to one of its jobs.
import { normalize } from "@coco/items";
import { newId, type AppEnv } from "./lib";

/** What makes two spellings one company: case, accents and spacing don't count, everything else does. */
export const companyKey = (name: string): string => normalize(name).trim().replace(/\s+/g, " ");

export interface Company {
	id: string;
	/** As it was first written. */
	name: string;
	researched_at: number | null;
}

/** The company with this name, made if it isn't there yet. */
export async function ensureCompany(env: AppEnv, name: string): Promise<Company> {
	const key = companyKey(name);
	await env.DB.prepare("INSERT INTO jobs_companies (id, name, name_key) VALUES (?, ?, ?) ON CONFLICT DO NOTHING").bind(newId(), name, key).run();
	return (await env.DB.prepare("SELECT id, name, researched_at FROM jobs_companies WHERE name_key = ?").bind(key).first<Company>())!;
}

/** Each a text, or the word "unknown". */
export const RESEARCH_TEXTS = ["product", "stack", "news", "funding", "blog", "github"] as const;

export type Research = Record<(typeof RESEARCH_TEXTS)[number], string> & {
	/** Why there are fewer contacts than usual; "" when there aren't. */
	contactsNote: string;
	researchedAt: number;
};

export interface Contact {
	id: string;
	name: string;
	role: string;
	link: string;
	facts: string;
	/** The owner's experience that fits this person. */
	matching: string;
}

/** The latest research about a company, however old, and who to write to. */
export async function getResearch(env: AppEnv, companyId: string | null): Promise<{ research: Research | null; contacts: Contact[] }> {
	if (!companyId) return { research: null, contacts: [] };
	const [row, contacts] = await Promise.all([
		env.DB.prepare("SELECT research, researched_at FROM jobs_companies WHERE id = ?").bind(companyId).first<{ research: string | null; researched_at: number }>(),
		env.DB.prepare("SELECT id, name, role, link, facts, matching FROM jobs_contacts WHERE company_id = ? AND current = 1 ORDER BY rowid").bind(companyId).all<Contact>(),
	]);
	return { research: row?.research ? { ...JSON.parse(row.research), researchedAt: row.researched_at } : null, contacts: contacts.results };
}
