// translate (a list of messages) and translateDocument (a whole mail with its formatting), both on translator.ts.
import type { AiError, TranslatedItem, TranslateDocumentRequest, TranslateDocumentResult, TranslateRequest, TranslateResult } from "@coco/ai-sdk";
import { readHtml } from "./html-reader";
import { MAX_CHARS_PER_REQUEST, MAX_CHARS_PER_TEXT, MAX_DOCUMENT_BYTES, MAX_DOCUMENT_CHARS, MAX_DOCUMENT_SEGMENTS, MAX_TEXTS } from "./limits";
import { Segment, segments, type Part } from "./segments";
import { readText } from "./text-reader";
import { cacheKey, dominant, normalize, segmentUnit, translateUnits, type TranslateEnv, type Unit } from "./translator";

const LANGUAGE_RE = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;

const fail = (error: AiError["error"], status: AiError["status"], message: string): AiError => ({ error, status, message });
const unavailable = () => fail("ai_unavailable", 502, "Translation is unavailable right now");
const badTarget = (target: unknown) =>
	typeof target !== "string" || !LANGUAGE_RE.test(target) ? fail("invalid_request", 400, "target must be a language code like en or pt-BR") : null;

function invalidTexts(req: TranslateRequest): AiError | null {
	if (req.source !== undefined && (typeof req.source !== "string" || !LANGUAGE_RE.test(req.source))) return fail("invalid_request", 400, "source must be a language code");
	if (!Array.isArray(req.texts) || req.texts.length === 0 || !req.texts.every((t) => typeof t === "string")) return fail("invalid_request", 400, "texts must be a non-empty array of strings");
	if (req.texts.length > MAX_TEXTS) return fail("too_large", 413, `At most ${MAX_TEXTS} texts per request`);
	if (req.texts.some((t) => t.length > MAX_CHARS_PER_TEXT)) return fail("too_large", 413, `A text is longer than ${MAX_CHARS_PER_TEXT} characters`);
	if (req.texts.reduce((n, t) => n + t.length, 0) > MAX_CHARS_PER_REQUEST) return fail("too_large", 413, `More than ${MAX_CHARS_PER_REQUEST} characters in one request`);
	return null;
}

export async function translate(env: TranslateEnv, req: TranslateRequest): Promise<TranslateResult | AiError> {
	const invalid = badTarget(req?.target) ?? invalidTexts(req);
	if (invalid) return invalid;
	const { target, texts } = req;
	const keys = await Promise.all(texts.map((t) => cacheKey(t, target)));
	const units = new Map<string, Unit>();
	texts.forEach((text, i) => {
		if (normalize(text) && !units.has(keys[i])) units.set(keys[i], { key: keys[i], text, segment: false });
	});
	const found = new Map<string, TranslatedItem>();
	if (!(await translateUnits(env, req, [...units.values()], found))) return unavailable();
	if (found.size < units.size) return unavailable(); // never a partial answer
	return { target, items: texts.map((text, i) => found.get(keys[i]) ?? { text, from: target.split("-")[0] }) };
}

function invalidDocument(req: TranslateDocumentRequest): AiError | null {
	for (const field of ["subject", "html", "text"] as const) {
		if (req[field] !== undefined && typeof req[field] !== "string") return fail("invalid_request", 400, `${field} must be a string`);
	}
	if (req.html !== undefined && req.text !== undefined) return fail("invalid_request", 400, "Send html or text, not both");
	if (req.html === undefined && req.text === undefined && req.subject === undefined) return fail("invalid_request", 400, "Nothing to translate");
	if ((req.subject?.length ?? 0) > MAX_CHARS_PER_TEXT) return fail("too_large", 413, `The subject is longer than ${MAX_CHARS_PER_TEXT} characters`);
	if ((req.html ?? req.text ?? "").length > MAX_DOCUMENT_BYTES) return fail("too_large", 413, "The document is too large");
	return null;
}

export async function translateDocument(env: TranslateEnv, req: TranslateDocumentRequest): Promise<TranslateDocumentResult | AiError> {
	const invalid = badTarget(req?.target) ?? invalidDocument(req);
	if (invalid) return invalid;
	const { target } = req;
	const subject = req.subject === undefined ? [] : segments(readText(req.subject), { html: false });
	const read = req.html !== undefined ? readHtml(req.html) : readText(req.text ?? "");
	const body = segments(read, { html: req.html !== undefined });

	// From the start as far as the limits go; the rest of a very long mail stays as it is.
	let truncated = !!read.at(-1)?.rest;
	let chars = 0;
	const units = new Map<string, Unit>();
	const chosen = new Map<Segment, string>();
	for (const part of [...subject, ...body]) {
		if (typeof part === "string") continue;
		chars += part.text.length;
		if (chars > MAX_DOCUMENT_CHARS || chosen.size >= MAX_DOCUMENT_SEGMENTS) {
			truncated = true;
			break;
		}
		const unit = await segmentUnit(part.text, target);
		if (!units.has(unit.key)) units.set(unit.key, unit);
		chosen.set(part, unit.key);
	}

	const found = new Map<string, TranslatedItem>();
	if (!(await translateUnits(env, req, [...units.values()], found))) return unavailable();
	// A segment without a usable answer stays in its language; a document without any was not translated.
	const done = [...units.values()].filter((u) => found.has(u.key));
	if (units.size && !done.length) return unavailable();

	const write = (parts: Part[]) =>
		parts
			.map((p) => {
				if (typeof p === "string") return p;
				const answer = chosen.has(p) ? found.get(chosen.get(p)!) : undefined;
				return answer ? p.render(answer.text) : p.raw;
			})
			.join("");
	return {
		target,
		from: dominant(done.map((u) => ({ text: u.text, from: found.get(u.key)!.from })), target),
		...(req.subject !== undefined ? { subject: write(subject) } : {}),
		...(req.html !== undefined ? { html: write(body) } : req.text !== undefined ? { text: write(body) } : {}),
		truncated,
	};
}
