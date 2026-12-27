// Reads a web page by itself, without any service: its status is the only sure sign that a page is gone. A page that is made by scripts
// has little text this way; what it tells search engines about itself (JSON-LD) is read too.
import { decode } from "./entities";
import { MAX_PAGE_BYTES, PAGE_TIMEOUT_MS } from "./limits";
import { USER_AGENT } from "./llm";

export interface Page {
	url: string;
	title: string;
	text: string;
}

const MAX_REDIRECTS = 5;
/** Names that mean something only inside a network. */
const PRIVATE = /(^|\.)(localhost|local|internal|intranet|lan|home|corp|private|home\.arpa|test|invalid|onion)$/;

/** The address when it is one of the public internet: a name, no number, and the usual port. Null: not to be fetched. */
export function publicUrl(address: unknown): string | null {
	if (typeof address !== "string" || address.length > 4000 || !URL.canParse(address)) return null;
	const url = new URL(address); // writes every spelling of an IPv4 address as four numbers
	const host = url.hostname.replace(/\.$/, "");
	if (!/^https?:$/.test(url.protocol) || url.username || url.password || url.port) return null;
	if (!host.includes(".") || host.startsWith("[") || /^[\d.]+$/.test(host) || PRIVATE.test(host)) return null;
	url.hash = "";
	return url.href;
}

/** `gone`: the site says that there is no such page. `null`: it couldn't be read here, whatever the reason. */
export async function fetchPage(address: string): Promise<Page | "gone" | null> {
	const signal = AbortSignal.timeout(PAGE_TIMEOUT_MS);
	try {
		let url = address;
		for (let hops = 0; hops <= MAX_REDIRECTS; hops++) {
			const r = await fetch(url, {
				redirect: "manual",
				signal,
				headers: { "User-Agent": `Mozilla/5.0 (compatible; ${USER_AGENT})`, Accept: "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5", "Accept-Language": "en,*;q=0.5" },
			});
			const to = r.status >= 300 && r.status < 400 ? r.headers.get("location") : null;
			if (to !== null) {
				await r.body?.cancel();
				// Every step is looked at: a public address may lead to one that isn't.
				const next = publicUrl(URL.canParse(to, url) ? new URL(to, url).href : null);
				if (!next) return null;
				url = next;
				continue;
			}
			const type = r.headers.get("content-type")?.toLowerCase() ?? "";
			const html = /\b(html|xml)\b/.test(type);
			if (!r.ok || !(html || type.startsWith("text/plain") || type.includes("json"))) {
				await r.body?.cancel();
				return r.status === 404 || r.status === 410 ? "gone" : null;
			}
			const source = await textOf(r, /charset="?([\w-]+)/.exec(type)?.[1]);
			return { url, ...(html ? await readPage(source) : { title: "", text: source.trim() }) };
		}
		return null;
	} catch {
		return null; // no connection, or too slow
	}
}

async function textOf(r: Response, charset = "utf-8"): Promise<string> {
	let decoder: TextDecoder;
	try {
		decoder = new TextDecoder(charset);
	} catch {
		decoder = new TextDecoder();
	}
	let text = "";
	let size = 0;
	if (r.body)
		for await (const part of r.body as unknown as AsyncIterable<Uint8Array>) {
			text += decoder.decode(part, { stream: true });
			size += part.length;
			if (size >= MAX_PAGE_BYTES) break; // leaving the loop cancels the rest
		}
	return text + decoder.decode();
}

const NOT_SHOWN = "script, style, noscript, template, svg, iframe, select, title";
const BLOCKS = "address, article, aside, blockquote, div, dd, dl, dt, fieldset, figcaption, footer, form, h1, h2, h3, h4, h5, h6, header, li, main, nav, ol, p, pre, section, table, td, th, tr, ul";

/** The words of a document. Line ends are where a browser begins a new line. */
export async function readPage(source: string): Promise<{ title: string; text: string }> {
	const [title, data]: string[][] = [[], []];
	const out: string[] = [];
	let hidden = 0;
	await new HTMLRewriter()
		.on(NOT_SHOWN, {
			element(e) {
				hidden++;
				e.onEndTag(() => void hidden--);
			},
		})
		// One inside a picture is hidden twice.
		.on("title", { text: (t) => void (hidden === 1 && title.push(t.text)) })
		.on('script[type="application/ld+json"]', { text: (t) => void data.push(t.text, t.lastInTextNode ? "\u0000" : "") })
		.on(BLOCKS, {
			element(e) {
				out.push("\n");
				e.onEndTag(() => void out.push("\n"));
			},
		})
		.on("br, hr", { element: () => void out.push("\n") })
		.onDocument({ text: (t) => void (hidden || out.push(t.text.replace(/\s+/g, " "))) })
		.transform(new Response(source))
		.arrayBuffer();
	const posting = data.join("").split("\u0000").map(postingIn).find((p) => p);
	let text = tidy(out.join(""));
	// The page may show it as well: then it isn't said twice.
	if (posting) {
		const words = tidy(posting.description.replace(/<(?:br|\/?(?:p|li|ul|ol|div|h\d))\b[^>]*>/gi, "\n").replace(/<[^>]*>/g, ""));
		const start = words.split("\n").find((l) => l.length > 40) ?? words;
		if (!text.includes(start.slice(0, 200))) text = `${text}\n\n${posting.facts}\n${words}`.trim();
	}
	return { title: tidy(title.join("")).replace(/\s+/g, " "), text };
}

const tidy = (raw: string) =>
	decode(raw)
		.text.replace(/[^\S\n]+/g, " ")
		.replace(/ ?\n ?/g, "\n")
		.replace(/\n{3,}/g, "\n\n")
		.trim();

/** A job posting as sites describe it to search engines (schema.org). */
function postingIn(json: string): { description: string; facts: string } | null {
	let value: any;
	try {
		value = JSON.parse(json);
	} catch {
		return null;
	}
	const job = [value, value?.["@graph"]].flat().find((v) => [v?.["@type"]].flat().includes("JobPosting"));
	if (typeof job?.description !== "string") return null;
	const { title, hiringOrganization, datePosted, validThrough, employmentType, jobLocation, jobLocationType, baseSalary } = job;
	const facts = { title, company: hiringOrganization?.name, datePosted, validThrough, employmentType, jobLocation, jobLocationType, baseSalary };
	// Some sites escape the markup of the description once more.
	return { description: /<\w/.test(job.description) ? job.description : decode(job.description).text, facts: JSON.stringify(facts) };
}
