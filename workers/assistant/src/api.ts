// What the page's script asks for (public/lab.js). A sentence is answered by a stream of JSON lines, as each model gets there.
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { allModels, isKey, writeDown } from "./hear";
import type { AppEnv, HonoEnv } from "./lib";

/** A minute of speech. */
const MAX_RECORDING = 1_950_000;
/** Each costs the user something. */
const MAX_MODELS = 12;

export const api = new Hono<HonoEnv>();
const mine = (c: { env: AppEnv; var: HonoEnv["Variables"] }) => c.env.LAB.getByName(String(c.var.identity.userId));

api.get("/lab", async (c) => {
	const [models, key] = await Promise.all([allModels(), mine(c).key()]);
	return c.json({ models, connected: !!key, most: MAX_MODELS });
});

/** The key goes in and is never given out again. */
api.put("/openrouter", async (c) => {
	const { key } = Object(await c.req.json().catch(() => null)) as { key?: unknown };
	if (typeof key !== "string" || !/^[\x21-\x7e]{10,300}$/.test(key.trim())) throw new HttpError(400, "That isn't an OpenRouter key");
	const good = await isKey(key.trim()).catch((e: unknown): never => {
		console.error("OpenRouter's key check", e);
		throw new HttpError(502, "OpenRouter didn't answer. Try again.");
	});
	if (!good) throw new HttpError(400, "OpenRouter doesn't take this key");
	await mine(c).setKey(key.trim());
	return c.body(null, 204);
});
api.delete("/openrouter", async (c) => {
	await mine(c).removeKey();
	return c.body(null, 204);
});

api.post("/hear", async (c) => {
	if (Number(c.req.header("content-length") ?? 0) > MAX_RECORDING + 100_000) throw new HttpError(413, "The recording is too long");
	const form = await c.req.raw.formData().catch(() => undefined);
	const file = form?.get("file") as unknown;
	if (!(file instanceof File) || !file.size) throw new HttpError(400, "Expected a recording");
	if (file.size > MAX_RECORDING) throw new HttpError(413, "The recording is too long");
	const language = String(form!.get("language") ?? "") || undefined;
	if (language && !/^[a-z]{2}$/.test(language)) throw new HttpError(400, "Expected the code of a language");
	const asked = new Set(form!.getAll("model").map(String));
	const [recording, all, key] = await Promise.all([file.arrayBuffer(), allModels(), mine(c).key()]);
	const models = all.filter((m) => asked.has(m.id));
	if (!models.length || models.length > MAX_MODELS) throw new HttpError(400, `Choose 1 to ${MAX_MODELS} models`);

	const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
	const writer = writable.getWriter();
	const encoder = new TextEncoder();
	const tell = (message: object) => void writer.write(encoder.encode(`${JSON.stringify(message)}\n`)).catch(() => {});
	const work = models.map(async ({ id }) => {
		const began = Date.now();
		try {
			const text = await writeDown(c.env, id, recording, language, key);
			tell({ model: id, text, ms: Date.now() - began });
		} catch (e) {
			console.error("model", id, e);
			tell({ model: id, failed: (e instanceof Error ? e.message : String(e)).slice(0, 300), ms: Date.now() - began });
		}
	});
	c.executionCtx.waitUntil(Promise.all(work).then(() => writer.close()).catch(() => {}));
	return new Response(readable, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store" } });
});
