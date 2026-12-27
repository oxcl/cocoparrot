// `GET` and `POST /transcribe`, mounted by a product behind its own cocoAuth:
//   api.route("/transcribe", voiceRoutes())
// GET says whether anyone here writes down speech, `{ on }`. POST takes a recording as the body, with its type and, in
// `?language=`, what is spoken when that is known: `{ text }`. docs/ai/API.md
import type { Identity } from "@coco/auth-sdk";
import { Hono, type Env } from "hono";
import { AI_LIMITS, isAiError, type AiBinding } from "./types";

type VoiceEnv = { Bindings: { AI?: AiBinding }; Variables: { identity: Identity } };

/** What the body is read into grows with what arrives, never beyond the limit: the length a caller names proves nothing. */
async function recording(body: ReadableStream<Uint8Array> | null): Promise<Uint8Array | null> {
	const parts: Uint8Array[] = [];
	let size = 0;
	if (body)
		for await (const part of body as unknown as AsyncIterable<Uint8Array>) {
			size += part.length;
			if (size > AI_LIMITS.maxAudioBytes) return null; // leaving the loop cancels the rest
			parts.push(part);
		}
	const all = new Uint8Array(size);
	let at = 0;
	for (const part of parts) {
		all.set(part, at);
		at += part.length;
	}
	return all;
}

export function voiceRoutes<E extends Env = Env>(): Hono<E> {
	const routes = new Hono<VoiceEnv>();
	routes.get("/", async (c) => c.json({ on: c.env.AI ? await c.env.AI.hears() : false }));
	routes.post("/", async (c) => {
		// A self-hosted server may run without Coco AI.
		if (!c.env.AI) return c.json({ error: "ai_off", message: "This server isn't set up for voice to text" }, 501);
		const audio = await recording(c.req.raw.body);
		if (!audio) return c.json({ error: "too_large", message: "The recording is too long" }, 413);
		const language = c.req.query("language");
		const result = await c.env.AI.transcribe({ userId: c.var.identity.userId, audio, type: c.req.header("content-type") ?? "", ...(language ? { language } : {}) });
		return isAiError(result) ? c.json({ error: result.error, message: result.message }, result.status) : c.json(result);
	});
	return routes as unknown as Hono<E>;
}
