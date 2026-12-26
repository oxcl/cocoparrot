// What the page's script asks for (public/lab.js). A sentence is answered by a stream of JSON lines, as each setup gets there.
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { acts, decide, WANTS, type Decision, type Heard, type Moment } from "./decide";
import { run, within, writeDown } from "./hear";
import { OpenAiError, type AppEnv, type HonoEnv } from "./lib";
import { setupOf, SETUPS, type Ear, type Setup } from "./setups";
import { EFFORTS, think, type Effort, type Turn } from "./think";

/** A minute of speech; a row of the store can't hold more either. */
const MAX_RECORDING = 1_950_000;
const MAX_TEXT = 2000;
const MAX_CHARACTER = 4000;
const UUID = /^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/;
const VOICES = ["luna", "thalia", "helena", "apollo", "orion", "arcas"];

export const api = new Hono<HonoEnv>();
const mine = (c: { env: AppEnv; var: HonoEnv["Variables"] }) => c.env.LAB.getByName(String(c.var.identity.userId));
const uuid = (id: unknown): string => {
	if (typeof id !== "string" || !UUID.test(id)) throw new HttpError(400, "Expected an id, a UUID");
	return id;
};
/** What OpenAI answered is shown: it is the user's account and they can act on it. */
const upstream = <T>(p: Promise<T>) =>
	p.catch((e: unknown): never => {
		console.error("openai", e);
		throw new HttpError(502, e instanceof Error ? e.message : String(e));
	});

api.get("/lab", async (c) => c.json({ setups: SETUPS.map(({ id, name, about }) => ({ id, name, about })), wants: Object.keys(WANTS), voices: VOICES, efforts: EFFORTS, connected: await mine(c).connected(), samples: await mine(c).samples() }));

api.post("/chatgpt/connect", async (c) => c.json(await upstream(mine(c).startLogin())));
api.post("/chatgpt/poll", async (c) => c.json({ connected: await upstream(mine(c).pollLogin()) }));
api.delete("/chatgpt", async (c) => {
	await mine(c).disconnect();
	return c.body(null, 204);
});

api.put("/samples/:id", async (c) => {
	const { recording, asked } = await sent(c.req.raw);
	const should = short(asked.should, 60);
	const [want] = should.split(":");
	if (!["ignore", "unfinished", "think"].includes(want) && !(Object.hasOwn(WANTS, want) && want !== "other")) throw new HttpError(400, "Expected what Coco should do");
	const text = short(asked.text, MAX_TEXT);
	if (!recording && !text) throw new HttpError(400, "Expected a recording or a text");
	if (!(await mine(c).keep(uuid(c.req.param("id")), should, text, recording))) throw new HttpError(409, "There are too many. Remove some first.");
	return c.body(null, 204);
});
api.get("/samples/:id/recording", async (c) => {
	const found = await mine(c).recording(uuid(c.req.param("id")));
	if (!found?.recording) throw new HttpError(404, "There is no such recording");
	return c.body(found.recording, 200, { "content-type": "audio/wav" });
});
api.delete("/samples/:id", async (c) => {
	await mine(c).forget(uuid(c.req.param("id")));
	return c.body(null, 204);
});

/** A sentence read aloud, as MP3. */
api.post("/say", async (c) => {
	const asked = await c.req.json<Record<string, unknown>>().catch(() => ({}) as Record<string, unknown>);
	const text = short(asked.text, MAX_TEXT);
	if (!text || !VOICES.includes(asked.voice as string)) throw new HttpError(400, "Expected a text and a voice");
	const sound = await within(10_000, run<ReadableStream>(c.env, "@cf/deepgram/aura-2-en", { text, speaker: asked.voice, encoding: "mp3" }));
	return new Response(sound, { headers: { "content-type": "audio/mpeg" } });
});

api.post("/hear", async (c) => {
	const lab = mine(c);
	const { recording, asked } = await sent(c.req.raw);
	let heard: Heard = recording ? { recording } : { text: short(asked.text, MAX_TEXT) };
	const replay = asked.sample !== undefined;
	if (replay) {
		const kept = await lab.recording(uuid(asked.sample));
		if (!kept) throw new HttpError(404, "There is no such sentence");
		heard = kept.recording ? { recording: kept.recording } : { text: kept.text };
	}
	if ("text" in heard && !heard.text) throw new HttpError(400, "Expected a recording or a text");
	const setups = list(asked.setups, 20).map(setupOf).filter((s) => s !== undefined);
	if (!setups.length) throw new HttpError(400, "Choose at least one setup");

	const before = (Array.isArray(asked.before) ? asked.before : []).slice(-12).flatMap((t): Turn[] => (t && (t.role === "user" || t.role === "assistant") && short(t.text, MAX_TEXT) ? [{ role: t.role, text: short(t.text, MAX_TEXT) }] : []));
	const moment: Moment = {
		before,
		away: asked.away === true,
		apps: list(asked.apps, 60).map((a) => a.slice(0, 40)).filter((a) => a !== "none"),
		screen: Object.fromEntries(list(asked.screen, 60).map((line, i) => [String(i + 1), line.slice(0, 120)])),
		forCoco: share(asked.forCoco, 0.3),
		sure: share(asked.sure, 0.7),
	};
	const languages = list(asked.languages, 5).filter((l) => /^[a-z]{2,3}$/.test(l));
	const began = Date.now();
	const stop = new AbortController();

	const { readable, writable } = new TransformStream<Uint8Array, Uint8Array>();
	const writer = writable.getWriter();
	const encoder = new TextEncoder();
	const tell = (message: object) => void writer.write(encoder.encode(`${JSON.stringify(message)}\n`)).catch(() => stop.abort());
	writer.closed.catch(() => stop.abort());
	const reason = (e: unknown) => (e instanceof Error ? e.message : String(e)).slice(0, 300);

	const ears = new Map<Ear, Promise<string>>();
	/** Each writes it down once, whoever needs it. */
	const written = (ear: Ear): Promise<string> => {
		if ("text" in heard) return Promise.resolve(heard.text);
		if (!ears.has(ear)) {
			const text = writeDown(c.env, ear, heard.recording, languages);
			ears.set(ear, text);
			text.then((text) => tell({ type: "written", ear, text, ms: Date.now() - began }), () => {});
		}
		return ears.get(ear)!;
	};
	const judge = async (setup: Setup): Promise<Decision & { text?: string; by?: string }> => {
		const text = setup.ear && (await written(setup.ear));
		if (text === "") return { does: "ignore", text, forCoco: 0, cutOff: 0, want: ["other", 0], app: ["none", 0] };
		const other = setup.unsure && setupOf(setup.unsure);
		// Its text is needed only if this one isn't sure, but then at once.
		if (other && other.ear) void written(other.ear).catch(() => {});
		// Who hears the sound itself can't tell whether it is talked to: before another one looks, only the command counts.
		const d = await decide(c.env, setup.decider, text === undefined ? heard : { text }, setup.unsure && !setup.ear ? { ...moment, forCoco: 0 } : moment);
		if (other && !acts(d.does) && !isQuestion(d)) return { ...(await judge(other)), by: other.name };
		return { ...d, text };
	};

	const all = setups.map(async (setup) => {
		try {
			const decision = await judge(setup);
			tell({ type: "decided", setup: setup.id, ms: Date.now() - began, ...decision });
			if (setup.id === asked.follow && decision.does === "think" && !replay) await answer(decision.text ?? (await written("whisper")));
		} catch (e) {
			console.error("setup", setup.id, e);
			tell({ type: "failed", setup: setup.id, ms: Date.now() - began, reason: reason(e) });
		}
	});
	const answer = async (text: string) => {
		if (!text) return;
		try {
			const login = await lab.login();
			if (!login) throw new OpenAiError("login", "ChatGPT isn't connected");
			const wanted = {
				model: c.env.AGENT_MODEL,
				effort: EFFORTS.includes(asked.effort as Effort) ? (asked.effort as Effort) : "low",
				character: short(asked.character, MAX_CHARACTER),
				timeZone: zone(asked.timeZone),
				turns: [...before, { role: "user" as const, text }],
				apps: moment.apps,
				screen: moment.screen,
			};
			await think(wanted, login, { say: (sentence) => tell({ type: "says", text: sentence, ms: Date.now() - began }), does: (tool, args) => tell({ type: "uses", tool, args, ms: Date.now() - began }) }, stop.signal);
			tell({ type: "answered", ms: Date.now() - began });
		} catch (e) {
			if (stop.signal.aborted) return;
			console.error("think", e);
			tell({ type: "unanswered", reason: e instanceof OpenAiError ? { login: "Connect ChatGPT below to get answers.", limit: "The ChatGPT plan is used up for now.", failed: "ChatGPT didn't answer." }[e.reason] : reason(e) });
		}
	};
	c.executionCtx.waitUntil(Promise.all(all).then(() => writer.close()).catch(() => {}));
	return new Response(readable, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store" } });
});

/** A form with a recording (`file`), if there is one, and what is `asked`, as JSON. */
async function sent(request: Request): Promise<{ recording: ArrayBuffer | null; asked: Record<string, any> }> {
	if (Number(request.headers.get("content-length") ?? 0) > MAX_RECORDING + 100_000) throw new HttpError(413, "The recording is too long");
	const form = await request.formData().catch(() => undefined);
	const file = form?.get("file") as unknown;
	if (file instanceof File && file.size > MAX_RECORDING) throw new HttpError(413, "The recording is too long");
	try {
		return { recording: file instanceof File && file.size ? await file.arrayBuffer() : null, asked: Object(JSON.parse(String(form!.get("asked")))) };
	} catch {
		throw new HttpError(400, "Expected a form");
	}
}

/** Plainly for the text model. What Nova 3 makes of a language it doesn't know reaches 0.73 for Coco and 0.4 for "other", real questions 0.88 and 0.79. */
const isQuestion = ({ forCoco, want: [want, sure] }: Decision) => want === "other" && forCoco >= 0.82 && sure >= 0.65;

const short = (v: unknown, max: number) => (typeof v === "string" ? v.trim().slice(0, max) : "");
const list = (v: unknown, max: number) => [...new Set((Array.isArray(v) ? v : []).filter((t): t is string => typeof t === "string" && !!t.trim()).map((t) => t.trim()))].slice(0, max);
const share = (v: unknown, usual: number) => (typeof v === "number" && v >= 0 && v <= 1 ? v : usual);
function zone(v: unknown): string {
	try {
		return new Intl.DateTimeFormat("en", { timeZone: String(v) }).resolvedOptions().timeZone;
	} catch {
		return "UTC";
	}
}
