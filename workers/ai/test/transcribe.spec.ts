import { afterEach, describe, expect, it, vi } from "vitest";
import { transcribe, voiceOf, type VoiceEnv } from "../src/transcribe";

afterEach(() => {
	vi.unstubAllGlobals();
	vi.restoreAllMocks();
});

const said = { userId: 1, audio: new Uint8Array([1, 2, 3]), type: "audio/ogg" };

describe("voice to text", () => {
	it("goes with who answers in text, unless it is chosen by itself", () => {
		expect(voiceOf({})).toBe("cloudflare");
		expect(voiceOf({ OPENCODE_API_KEY: "k" })).toBe("cloudflare");
		expect(voiceOf({ AI_URL: "chatgpt" })).toBe("chatgpt");
		expect(voiceOf({ AI_URL: "off" })).toBe("off");
		expect(voiceOf({ AI_URL: "https://ai.example/v1" })).toBe("off");
		expect(voiceOf({ AI_URL: "https://ai.example/v1", VOICE_URL: "cloudflare" })).toBe("cloudflare");
		expect(voiceOf({ AI_URL: "chatgpt", VOICE_URL: "off" })).toBe("off");
	});

	it("Whisper on Workers AI", async () => {
		const run = vi.fn(async (..._: unknown[]) => ({ text: "Hi" }));
		expect(await transcribe({ AI: { run } as never }, { ...said, language: "de" })).toEqual({ text: "Hi" });
		expect(run.mock.calls[0].slice(0, 2)).toEqual(["@cf/openai/whisper-large-v3-turbo", { audio: "AQID", vad_filter: true, language: "de" }]);
	});

	it("a service of the person's own, with a key or without", async () => {
		const fetchMock = vi.fn(async (_url: string, _init: RequestInit) => Response.json({ text: "" }));
		vi.stubGlobal("fetch", fetchMock);
		const own: VoiceEnv = { VOICE_URL: "https://ai.example/v1/", VOICE_MODEL: "whisper-1", VOICE_KEY: "k" };
		expect(await transcribe(own, said)).toEqual({ text: "" }); // nothing was said
		const [url, init] = fetchMock.mock.calls[0];
		const form = init.body as FormData;
		expect([url, form.get("model"), (form.get("file") as File).name]).toEqual(["https://ai.example/v1/audio/transcriptions", "whisper-1", "voice.ogg"]);
		expect(new Headers(init.headers).get("authorization")).toBe("Bearer k");
		await transcribe({ ...own, VOICE_KEY: undefined }, said);
		expect(new Headers(fetchMock.mock.calls[1][1].headers).get("authorization")).toBeNull();
	});

	it("refuses what isn't a recording, and says nothing of what the service answered", async () => {
		const log = vi.spyOn(console, "error").mockImplementation(() => {});
		for (const bad of [{ type: "text/plain" }, { type: "constructor" }, { audio: new Uint8Array() }, { language: "deutsch!" }]) expect(await transcribe({}, { ...said, ...bad })).toMatchObject({ status: 400 });
		expect(await transcribe({}, { ...said, audio: new Uint8Array(21 * 1024 * 1024) })).toMatchObject({ status: 413 });
		vi.stubGlobal("fetch", async () => new Response("secret", { status: 500 }));
		expect(await transcribe({ VOICE_URL: "https://ai.example/v1" }, said)).toEqual({ error: "ai_unavailable", status: 502, message: "The AI is unavailable right now" });
		expect(log.mock.calls).toEqual([["llm provider failed", "own voice", "http_500"]]);
	});
});
