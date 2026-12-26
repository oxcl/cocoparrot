// `POST /translate` and `POST /translate/document`, mounted by a product behind its own cocoAuth:
//   api.route("/translate", translateRoutes())
// Needs bindings { AI: AiBinding } and variables { identity: Identity } (set by cocoAuth). docs/ai/API.md
import type { Identity } from "@coco/auth-sdk";
import { HttpError, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { AI_LIMITS, isAiError, type AiBinding, type AiError, type TranslateDocumentResult, type TranslateResult } from "./types";

type AiEnv = { Bindings: { AI: AiBinding }; Variables: { identity: Identity } };

/** 50 texts of up to 8000 chars, 40 000 in total, up to 4 bytes per char in the worst case, plus slack. */
const MAX_BODY_BYTES = 256 * 1024;

const answer = (c: Context<AiEnv>, result: TranslateResult | TranslateDocumentResult | AiError) => {
	if (!isAiError(result)) return c.json(result);
	if (result.error === "ai_unavailable") return c.json({ error: result.error }, result.status);
	if (result.error === "ai_off") return c.json({ error: result.error, message: result.message }, result.status);
	return c.json({ error: result.message ?? result.error }, result.status);
};

/** An optional field of the body, checked. */
function optional(body: Record<string, unknown>, field: string, type: "string"): string | undefined;
function optional(body: Record<string, unknown>, field: string, type: "boolean"): boolean | undefined;
function optional(body: Record<string, unknown>, field: string, type: "string" | "boolean") {
	const value = body[field];
	if (value !== undefined && typeof value !== type) throw new HttpError(400, `${field} must be a ${type}`);
	return value;
}

function required(body: Record<string, unknown>): string {
	if (typeof body.target !== "string") throw new HttpError(400, "target must be a language code");
	return body.target;
}

export function translateRoutes() {
	const routes = new Hono<AiEnv>();
	// A self-hosted server may run without Coco AI.
	routes.use(async (c, next) => (c.env.AI ? next() : c.json({ error: "ai_off", message: "This server isn't set up for translation" }, 501)));
	routes.post("/", async (c) => {
		const body = await readJsonObject(c, { maxBytes: MAX_BODY_BYTES });
		const { texts } = body;
		if (!Array.isArray(texts) || texts.length === 0 || !texts.every((t) => typeof t === "string")) throw new HttpError(400, "texts must be a non-empty array of strings");
		if (texts.length > AI_LIMITS.maxTexts) throw new HttpError(413, `At most ${AI_LIMITS.maxTexts} texts per request`);
		return answer(
			c,
			await c.env.AI.translate({
				userId: c.var.identity.userId,
				target: required(body),
				texts,
				source: optional(body, "source", "string"),
				fresh: optional(body, "fresh", "boolean"),
			}),
		);
	});
	routes.post("/document", async (c) => {
		const body = await readJsonObject(c, { maxBytes: AI_LIMITS.maxDocumentBytes });
		return answer(
			c,
			await c.env.AI.translateDocument({
				userId: c.var.identity.userId,
				target: required(body),
				subject: optional(body, "subject", "string"),
				html: optional(body, "html", "string"),
				text: optional(body, "text", "string"),
				fresh: optional(body, "fresh", "boolean"),
			}),
		);
	});
	return routes;
}
