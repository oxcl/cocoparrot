// What the page's script asks for (public/lab.js).
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { answer, ANSWERERS, THINKING, type Answerer, type Turn } from "./answer";
import { GPT_LIVE } from "./gptlive";
import { GATES, isForIt, type Line } from "./gate";
import type { AppEnv, HonoEnv } from "./lib";
import { recordings } from "./recordings";
import { isKey, notConnected, passFor, SERVICES, type Login, type Service } from "./services";

export const api = new Hono<HonoEnv>();
api.route("/recordings", recordings);
const mine = (c: { env: AppEnv; var: HonoEnv["Variables"] }) => c.env.LAB.getByName(String(c.var.identity.userId));

const serviceOf = (name: string): Service => {
	const service = SERVICES.find((s) => s === name);
	if (!service) throw new HttpError(404, "There is no such service");
	return service;
};

api.get("/lab", async (c) => {
	const [keys, connected] = await Promise.all([mine(c).keys(), mine(c).connected()]);
	return c.json({ keys: Object.keys(keys), connected, gates: GATES, answerers: ANSWERERS, gptLive: GPT_LIVE });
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

/** `live`: to have the microphone written down; `speak`: to have an answer said. */
const PASSES = { live: "realtime_scribe", speak: "ttd_websocket" } as const;
api.post("/pass/:for{live|speak}", async (c) => {
	const { elevenlabs } = await mine(c).keys();
	if (!elevenlabs) throw new HttpError(409, "It needs your ElevenLabs key");
	const use = c.req.param("for") as keyof typeof PASSES;
	const token = await passFor(elevenlabs, PASSES[use]).catch((e: unknown): never => {
		console.error("pass", use, e);
		throw new HttpError(502, `ElevenLabs: ${e instanceof Error ? e.message : e}`);
	});
	return c.json({ token });
});

/** Is what was just said for the assistant, and all of it? */
api.post("/gate", async (c) => {
	const asked = Object(await c.req.json().catch(() => null)) as Record<string, unknown>;
	const name = short(asked.name, 40);
	const now = lines(asked.now).map((l) => `${l.who}: ${l.text}`);
	const gate = GATES.find((g) => g.id === asked.gate);
	if (!name || !now.length || !gate) throw new HttpError(400, "Expected a name, a model and what was said");
	const began = Date.now();
	const decided = await isForIt(c.env, gate.id, name, lines(asked.before), now).catch((e: unknown): never => {
		console.error("gate", e);
		throw new HttpError(502, e instanceof Error ? e.message.slice(0, 300) : String(e));
	});
	return c.json({ ...decided, ms: Date.now() - began });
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

/** A call with GPT Live: a stream of JSON lines for as long as it lasts (src/gptlive.ts). */
api.post("/gpt-live", async (c) => {
	const asked = Object(await c.req.json().catch(() => null)) as Record<string, unknown>;
	const name = short(asked.name, 40);
	const { sdp } = asked;
	if (!name || typeof sdp !== "string" || !sdp.startsWith("v=0") || sdp.length > 50_000) throw new HttpError(400, "Expected a name and a WebRTC offer");
	const call = await mine(c).callGptLive({ name, sdp, timeZone: timeZoneOf(asked.timeZone) }).catch(orSay);
	if (!call) throw new HttpError(409, "Connect ChatGPT first");
	return new Response(call, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" } });
});

/** The user interrupted GPT Live: how much they heard of its answer. */
api.post("/gpt-live/heard", async (c) => {
	const { heard } = Object(await c.req.json().catch(() => null)) as { heard?: unknown };
	if (typeof heard !== "string") throw new HttpError(400, "Expected what was heard");
	await mine(c).heard(heard.trim().slice(-2000));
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
	const login = await loginFor(c, model).catch(orSay);
	if (!login) throw new HttpError(409, model.from === "chatgpt" ? "Connect ChatGPT first" : "It needs your DeepSeek key");
	const stop = new AbortController();
	const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
	const writer = writable.getWriter();
	const encoder = new TextEncoder();
	// Nobody reads it any more: the model may stop.
	const tell = (message: object) => void writer.write(encoder.encode(`${JSON.stringify(message)}\n`)).catch(() => stop.abort());
	const work = async () => {
		try {
			for await (const text of answer(c.env, model, { name, thinking, timeZone, turns, silent: asked.silent === true }, login, stop.signal)) tell({ text });
			tell({ ms: Date.now() - began });
		} catch (e) {
			if (stop.signal.aborted) return;
			console.error("answer", model.id, e);
			tell({ failed: (e instanceof Error ? e.message : String(e)).slice(0, 300) });
		}
	};
	c.executionCtx.waitUntil(work().then(() => writer.close()).catch(() => {}));
	return new Response(readable, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store" } });
});
/** The user's ChatGPT plan; undefined if it has to be connected first. */
async function chatGpt(c: Parameters<typeof mine>[0]): Promise<Login | undefined> {
	const lab = mine(c);
	const headers = await lab.login();
	if (!headers) return undefined;
	const login: Login = {
		headers,
		renew: async () => (await lab.login(login.headers.authorization)) ?? notConnected(),
	};
	return login;
}
/** Whose account an answer is on; undefined if the user has to give it first. */
async function loginFor(c: Parameters<typeof mine>[0], { from }: Answerer): Promise<Login | undefined> {
	if (from === "cloudflare") return { headers: {} };
	if (from === "chatgpt") return chatGpt(c);
	const { deepseek } = await mine(c).keys();
	return deepseek ? { headers: { authorization: `Bearer ${deepseek}` } } : undefined;
}
function timeZoneOf(v: unknown): string {
	try {
		return new Intl.DateTimeFormat("en", { timeZone: String(v) }).resolvedOptions().timeZone;
	} catch {
		return "UTC";
	}
}
