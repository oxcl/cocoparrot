// What the page's script asks for (public/lab.js). A sentence is answered by a stream of JSON lines, as each model gets there.
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { answer, ANSWERERS, THINKING, type Turn } from "./answer";
import { GATES, isForIt, type Line } from "./gate";
import { allModels, isKey, livePass, SERVICES, writeDown, type Service } from "./hear";
import type { AppEnv, HonoEnv } from "./lib";

/** A minute of speech. */
const MAX_RECORDING = 1_950_000;
/** Each costs the user something. */
const MAX_MODELS = 12;

export const api = new Hono<HonoEnv>();
const mine = (c: { env: AppEnv; var: HonoEnv["Variables"] }) => c.env.LAB.getByName(String(c.var.identity.userId));

const serviceOf = (name: string): Service => {
	const service = SERVICES.find((s) => s === name);
	if (!service) throw new HttpError(404, "There is no such service");
	return service;
};

api.get("/lab", async (c) => {
	const [models, keys, connected] = await Promise.all([allModels(), mine(c).keys(), mine(c).connected()]);
	return c.json({ models, keys: Object.keys(keys), connected, most: MAX_MODELS, gates: GATES, answerers: ANSWERERS });
});

/** A key goes in and is never given out again. */
api.put("/keys/:service", async (c) => {
	const service = serviceOf(c.req.param("service"));
	const { key } = Object(await c.req.json().catch(() => null)) as { key?: unknown };
	if (typeof key !== "string" || !/^[\x21-\x7e]{10,300}$/.test(key.trim())) throw new HttpError(400, "That isn't a key");
	const good = await isKey(service, key.trim()).catch((e: unknown): never => {
		console.error("key check", e);
		throw new HttpError(502, "The key couldn't be checked. Try again.");
	});
	if (!good) throw new HttpError(400, "This key isn't accepted");
	await mine(c).setKey(service, key.trim());
	return c.body(null, 204);
});
api.delete("/keys/:service", async (c) => {
	await mine(c).removeKey(serviceOf(c.req.param("service")));
	return c.body(null, 204);
});

/** WeSpeaker's CAM++, trained on VoxCeleb (CC BY 4.0): tells voices apart, in the browser (public/voice.js), which keeps it. */
const VOICE_MODEL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_CAM++.onnx";
api.get("/voice-model", async (c) => {
	const r = await fetch(VOICE_MODEL, { cf: { cacheTtl: 2_592_000, cacheEverything: true } });
	if (!r.ok) throw new HttpError(502, "The voice model couldn't be loaded");
	return new Response(r.body, { headers: { "content-type": "application/octet-stream" } });
});

api.post("/live", async (c) => {
	const { elevenlabs } = await mine(c).keys();
	if (!elevenlabs) throw new HttpError(409, "Live needs your ElevenLabs key");
	const token = await livePass(elevenlabs).catch((e: unknown): never => {
		console.error("live", e);
		throw new HttpError(502, `ElevenLabs: ${e instanceof Error ? e.message : e}`);
	});
	return c.json({ token });
});

/** Is what was just said for the assistant? */
api.post("/gate", async (c) => {
	const asked = Object(await c.req.json().catch(() => null)) as Record<string, unknown>;
	const name = short(asked.name, 40);
	const now = lines(asked.now).map((l) => `${l.who}: ${l.text}`);
	const gate = GATES.find((g) => g.id === asked.gate);
	if (!name || !now.length || !gate) throw new HttpError(400, "Expected a name, a model and what was said");
	const began = Date.now();
	const sure = await isForIt(c.env, gate.id, name, lines(asked.before), now).catch((e: unknown): never => {
		console.error("gate", e);
		throw new HttpError(502, e instanceof Error ? e.message.slice(0, 300) : String(e));
	});
	return c.json({ sure, ms: Date.now() - began });
});
const short = (v: unknown, max: number) => (typeof v === "string" ? v.trim().slice(0, max) : "");
/** The last lines of a conversation. */
const lines = (v: unknown): Line[] =>
	(Array.isArray(v) ? v : []).slice(-15).flatMap((l) => {
		const text = short(l?.text, 500);
		return text ? [{ who: short(l.who, 40) || "Someone", text, ago: Math.round(Number(l.ago) || 0), forIt: l.forIt === true }] : [];
	});

/** The user's ChatGPT plan: they enter a code at ChatGPT, and the page asks until that is done. */
const orSay = (e: unknown): never => {
	throw new HttpError(502, e instanceof Error ? e.message : String(e));
};
api.post("/chatgpt/connect", async (c) => c.json(await mine(c).startLogin().catch(orSay)));
api.post("/chatgpt/poll", async (c) => c.json({ connected: await mine(c).pollLogin().catch(orSay) }));
api.delete("/chatgpt", async (c) => {
	await mine(c).disconnect();
	return c.body(null, 204);
});

/** Answers what was said to the assistant: { text } for each piece, then { ms }, or { failed }. */
api.post("/answer", async (c) => {
	const asked = Object(await c.req.json().catch(() => null)) as Record<string, unknown>;
	const name = short(asked.name, 40);
	const model = ANSWERERS.find((a) => a.id === asked.model);
	const thinking = THINKING.find((t) => t === asked.thinking);
	const turns = (Array.isArray(asked.turns) ? asked.turns : []).slice(-40).flatMap((t): Turn[] => {
		const text = short(t?.text, 4000);
		return text ? [{ role: t.role === "assistant" ? "assistant" : "user", text }] : [];
	});
	if (!name || !model || !thinking || turns.at(-1)?.role !== "user") throw new HttpError(400, "Expected a name, a model and what was said");
	const timeZone = timeZoneOf(asked.timeZone);
	const began = Date.now();
	const login = await (model.from === "chatgpt" ? mine(c).login() : mine(c).keys().then(({ deepseek }) => deepseek && { authorization: `Bearer ${deepseek}` })).catch(orSay);
	if (!login) throw new HttpError(409, model.from === "chatgpt" ? "Connect ChatGPT first" : "It needs your DeepSeek key");
	const stop = new AbortController();
	const { tell, close, response } = jsonLines(() => stop.abort());
	const work = async () => {
		try {
			for await (const text of answer(model, { name, thinking, timeZone, turns }, login, stop.signal)) tell({ text });
			tell({ ms: Date.now() - began });
		} catch (e) {
			if (stop.signal.aborted) return;
			console.error("answer", model.id, e);
			tell({ failed: (e instanceof Error ? e.message : String(e)).slice(0, 300) });
		}
	};
	c.executionCtx.waitUntil(work().then(close));
	return response;
});
function timeZoneOf(v: unknown): string {
	try {
		return new Intl.DateTimeFormat("en", { timeZone: String(v) }).resolvedOptions().timeZone;
	} catch {
		return "UTC";
	}
}

/** An answer of JSON lines that is sent as it comes. `onLeft`: nobody reads it any more. */
function jsonLines(onLeft?: () => void) {
	const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
	const writer = writable.getWriter();
	const encoder = new TextEncoder();
	return {
		tell: (message: object) => void writer.write(encoder.encode(`${JSON.stringify(message)}\n`)).catch(() => onLeft?.()),
		close: () => writer.close().catch(() => {}),
		response: new Response(readable, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store" } }),
	};
}

api.post("/hear", async (c) => {
	if (Number(c.req.header("content-length") ?? 0) > MAX_RECORDING + 100_000) throw new HttpError(413, "The recording is too long");
	const form = await c.req.raw.formData().catch(() => undefined);
	const file = form?.get("file") as unknown;
	if (!(file instanceof File) || !file.size) throw new HttpError(400, "Expected a recording");
	if (file.size > MAX_RECORDING) throw new HttpError(413, "The recording is too long");
	const language = String(form!.get("language") ?? "") || undefined;
	if (language && !/^[a-z]{2}$/.test(language)) throw new HttpError(400, "Expected the code of a language");
	const asked = new Set(form!.getAll("model").map(String));
	const [recording, all, keys] = await Promise.all([file.arrayBuffer(), allModels(), mine(c).keys()]);
	const models = all.filter((m) => asked.has(m.id));
	if (!models.length || models.length > MAX_MODELS) throw new HttpError(400, `Choose 1 to ${MAX_MODELS} models`);

	const { tell, close, response } = jsonLines();
	const work = models.map(async (model) => {
		const { id } = model;
		const began = Date.now();
		try {
			const text = await writeDown(c.env, model, recording, language, keys);
			tell({ model: id, text, ms: Date.now() - began });
		} catch (e) {
			console.error("model", id, e);
			tell({ model: id, failed: (e instanceof Error ? e.message : String(e)).slice(0, 300), ms: Date.now() - began });
		}
	});
	c.executionCtx.waitUntil(Promise.all(work).then(close));
	return response;
});
