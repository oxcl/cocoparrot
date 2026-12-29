// A fake Coco AI worker for product tests. Plain JavaScript on purpose: Miniflare loads auxiliary workers as-is.
// Load it with fakeAiWorker() from "@coco/ai-sdk/testing/vitest" and bind it like the real one:
//   "services": [{ "binding": "AI", "service": "coco-ai", "entrypoint": "AiService" }]
// translate() answers "[<target>] <text>" with from "xx", unless a text contains one of the trigger words:
//   UNAVAILABLE  → { error: "ai_unavailable", status: 502 }
//   "ENGLISH:"   → the text unchanged with from = target (already in the target language)
// search() finds two pages about the query, none for "NOTHING"; read() gives a page of the address, "page_gone" for one with "gone" in it and
// "page_unreadable" for one with "blocked".
// decide() is sure of yes when "SPAM" is in the text, and won't say with "REFUSED".
// transcribe() answers what it was given. step() is the scripted model of scripted-model.js (POST /script queues its turns).
// Calls are recorded: GET /calls lists translate requests, GET /steps the step requests (through the AI binding's
// fetch()), POST /reset clears them and the script.
import { WorkerEntrypoint } from "cloudflare:workers";
import { nextTurn, script } from "./scripted-model.js";

const calls = [];
const steps = [];

const TARGET = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;
const badTarget = (req) => (TARGET.test(req.target ?? "") ? null : { error: "invalid_request", status: 400, message: "Unsupported target language" });
const trouble = (all) => (all.includes("UNAVAILABLE") ? { error: "ai_unavailable", status: 502 } : null);

/** Everything before the first text of an HTML document. */
const HTML_START = /^(?:\s+|<!--[\s\S]*?-->|<(style|script|title)\b[\s\S]*?<\/\1\s*>|<[/!?a-zA-Z](?:"[^"]*"|'[^']*'|[^"'>])*>)*/i;
const firstText = (doc, html) => (html ? HTML_START : /^\s*/).exec(doc)[0].length;

export class AiService extends WorkerEntrypoint {
	fetch(request) {
		return handle(request);
	}

	async step(req) {
		steps.push(req);
		const turn = await nextTurn(req.messages);
		return turn.error ? turn : { text: turn.text, toolCalls: turn.toolCalls.map((c, i) => ({ id: `fake_${steps.length}_${i}`, ...c })) };
	}

	async writes() {
		return true;
	}

	async hears() {
		return true;
	}

	async transcribe(req) {
		if (!req.type.startsWith("audio/")) return { error: "invalid_request", status: 400, message: "Bad recording" };
		return { text: `${req.audio.length} bytes of ${req.type} in ${req.language ?? "any language"} for ${req.userId}` };
	}

	async decides() {
		return true;
	}

	async decide(req) {
		const error = trouble(req.about);
		if (error) return error;
		const p = req.about.includes("REFUSED") ? null : req.about.includes("SPAM") ? 0.99 : 0.02;
		return { answers: Object.fromEntries(Object.keys(req.questions).map((name) => [name, p])) };
	}

	async searches() {
		return true;
	}

	async search(req) {
		if (req.query.includes("NOTHING")) return { results: [] };
		return { results: [1, 2].map((n) => ({ title: `${req.query} ${n}`, url: `https://found.example/${n}`, text: `About ${req.query}` })) };
	}

	async talks() {
		return true;
	}

	async read(req) {
		if (req.url.includes("gone")) return { error: "page_gone", status: 410, message: "The page is gone" };
		if (req.url.includes("blocked")) return { error: "page_unreadable", status: 422, message: "The page couldn't be read" };
		return { url: req.url, title: "A page", text: `The text of ${req.url}`, truncated: false };
	}

	async translate(req) {
		calls.push(req);
		const error = badTarget(req) ?? trouble(req.texts.join("\n"));
		if (error) return error;
		return {
			target: req.target,
			items: req.texts.map((t) => (t.startsWith("ENGLISH:") ? { text: t, from: req.target } : { text: `[${req.target}] ${t}`, from: "xx" })),
		};
	}

	async translateDocument(req) {
		calls.push(req);
		const { target, subject, html, text } = req;
		if (html !== undefined && text !== undefined) return { error: "invalid_request", status: 400, message: "Send html or text, not both" };
		if (subject === undefined && html === undefined && text === undefined) return { error: "invalid_request", status: 400, message: "Nothing to translate" };
		const error = badTarget(req) ?? trouble([subject, html, text].join("\n"));
		if (error) return error;
		const main = html ?? text ?? subject;
		const same = main.startsWith("ENGLISH:", firstText(main, html !== undefined));
		const mark = (doc, isHtml = false) => {
			const at = firstText(doc, isHtml);
			return same || at === doc.length ? doc : `${doc.slice(0, at)}[${target}] ${doc.slice(at)}`;
		};
		return {
			target,
			from: same ? target : "xx",
			...(subject !== undefined ? { subject: mark(subject) } : {}),
			...(html !== undefined ? { html: mark(html, true) } : {}),
			...(text !== undefined ? { text: mark(text) } : {}),
			truncated: false,
		};
	}
}

async function handle(request) {
	const url = new URL(request.url);
	if (url.pathname === "/calls") return Response.json(calls);
	if (url.pathname === "/steps") return Response.json(steps);
	if (url.pathname === "/script" && request.method === "POST") {
		script.push(...(await request.json()));
		return Response.json({ ok: true });
	}
	if (url.pathname === "/reset" && request.method === "POST") {
		calls.length = 0;
		steps.length = 0;
		script.length = 0;
		return Response.json({ ok: true });
	}
	return new Response("fake coco-ai", { status: 404 });
}

export default { fetch: handle };
