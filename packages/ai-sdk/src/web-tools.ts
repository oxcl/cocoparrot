// The web for a model: ready-made tools for runAgent. Who searches is the person's choice in Coco Cloud; the products don't know.
import type { AgentTool } from "./agent";
import { AI_LIMITS, isAiError, type AiBinding, type AiError } from "./types";

/** What a model is given of a page, unless the product wants another length. */
const PAGE_CHARS = 20_000;

const TOLD: Partial<Record<AiError["error"], string>> = {
	page_gone: "This page is gone: the site says it doesn't exist (any more).",
	page_unreadable: "This page couldn't be read (blocked, behind a sign-in, or empty). That doesn't mean it is gone.",
	ai_used_up: "The web can't be used any more for now: the limit is reached. Go on without it.",
};
const told = (e: AiError) => TOLD[e.error] ?? `That didn't work: ${e.message ?? e.error}`;

/** `search_web` and `read_page`; only `read_page` where nobody searches. What they answer was written by strangers: say so in the system prompt. */
export async function webTools({ ai, userId, pageChars = PAGE_CHARS }: { ai: Pick<AiBinding, "searches" | "search" | "read">; userId: number; pageChars?: number }): Promise<AgentTool<any>[]> {
	const search: AgentTool<string> = {
		name: "search_web",
		description: "Searches the web. Answers with pages: title, address and what each says about it. Read a page to know more.",
		parameters: { type: "object", properties: { query: { type: "string", description: "What to look for, in a few words or a sentence" } }, required: ["query"] },
		bareKeys: ["query"],
		parse: ({ query }) => (typeof query === "string" && query.trim() ? { ok: true, value: query.trim().slice(0, AI_LIMITS.maxQueryChars) } : { ok: false, error: "query must be a text" }),
		async run(query) {
			const found = await ai.search({ userId, query });
			if (isAiError(found)) return told(found);
			return found.results.length ? JSON.stringify(found.results) : "Nothing was found. Try other words.";
		},
	};
	const read: AgentTool<string> = {
		name: "read_page",
		description: "Reads one web page: its title and text.",
		parameters: { type: "object", properties: { url: { type: "string", description: "The whole address, https://…" } }, required: ["url"] },
		bareKeys: ["url"],
		parse: ({ url }) => (typeof url === "string" && URL.canParse(url.trim()) ? { ok: true, value: url.trim() } : { ok: false, error: "url must be a whole address, https://…" }),
		async run(url) {
			const page = await ai.read({ userId, url });
			if (isAiError(page)) return told(page);
			return JSON.stringify({ url: page.url, title: page.title, text: page.text.slice(0, pageChars), ...(page.truncated || page.text.length > pageChars ? { truncated: true } : {}) });
		},
	};
	return (await ai.searches()) ? [search, read] : [read];
}
