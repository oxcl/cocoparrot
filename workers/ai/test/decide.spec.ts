import { afterEach, describe, expect, it, vi } from "vitest";
import { decide, decidesOf, type DecideEnv } from "../src/decide";

afterEach(() => {
	vi.unstubAllGlobals();
	vi.restoreAllMocks();
});

const asked = { userId: 1, about: "You won!", questions: { spam: { ask: "Is it spam?", yes: "Advertising", no: "Anything else" } } };
const systemOne = { state: "You won!", questions: { spam: { type: "noul", instructions: "Is it spam?", criteria: { true: "Advertising", false: "Anything else" } } } };

describe("decisions", () => {
	it("are Cloudflare's until somebody else is chosen or AI is off", () => {
		const AI = { run: vi.fn() } as never;
		expect(decidesOf({ AI })).toBe("cloudflare");
		expect(decidesOf({ AI, AI_URL: "chatgpt" })).toBe("cloudflare");
		expect(decidesOf({ AI_URL: "off" })).toBe("off");
		expect(decidesOf({ AI_URL: "off", DECIDE_URL: "cloudflare" })).toBe("cloudflare");
		expect(decidesOf({ DECIDE_URL: "off" })).toBe("off");
	});

	it("Clef on Workers AI", async () => {
		const run = vi.fn(async (..._: unknown[]) => ({ answers: { spam: { type: "noul", noul: 0.97 } } }));
		expect(await decide({ AI: { run } as never }, asked)).toEqual({ answers: { spam: 0.97 } });
		expect(run.mock.calls[0].slice(0, 2)).toEqual(["@cf/cloudflare/clef-2", { model: "clef-2", ...systemOne }]);
	});

	it.each([
		["https://openrouter.ai/api/v1", "https://openrouter.ai/api/v1/decisions"],
		["https://api.typesafe.ai/v1/systemone", "https://api.typesafe.ai/v1/systemone"],
	])("Jev at %s", async (address, called) => {
		const fetchMock = vi.fn(async (_url: string, _init: RequestInit) => Response.json({ answers: { spam: { type: "noul", noul: 0.05 } } }));
		vi.stubGlobal("fetch", fetchMock);
		expect(await decide({ DECIDE_URL: address, DECIDE_MODEL: "jev", DECIDE_KEY: "k" }, asked)).toEqual({ answers: { spam: 0.05 } });
		const [url, init] = fetchMock.mock.calls[0];
		expect([url, JSON.parse(init.body as string), new Headers(init.headers).get("authorization")]).toEqual([called, { model: "jev", ...systemOne }, "Bearer k"]);
	});

	it("any other service the way OpenAI does it, with a key or without", async () => {
		const fetchMock = vi.fn(async (_url: string, _init: RequestInit) => Response.json({ answers: [{ type: "predicate", name: "spam", probability: 1 }] }));
		vi.stubGlobal("fetch", fetchMock);
		expect(await decide({ DECIDE_URL: "https://ai.example/v1/", DECIDE_MODEL: "m" }, asked)).toEqual({ answers: { spam: 1 } });
		const [url, init] = fetchMock.mock.calls[0];
		expect(url).toBe("https://ai.example/v1/decisions");
		expect(JSON.parse(init.body as string)).toEqual({ model: "m", input: "You won!", questions: [{ type: "predicate", name: "spam", instructions: "Is it spam?\nYes: Advertising\nNo: Anything else" }] });
		expect(new Headers(init.headers).get("authorization")).toBeNull();
	});

	it("null for what the model won't say, or says without sense", async () => {
		for (const a of [{ type: "refusal" }, { type: "noul", noul: 7 }, { type: "noul", noul: "0.9" }, undefined])
			expect(await decide({ AI: { run: async () => ({ answers: { spam: a } }) } as never }, asked)).toEqual({ answers: { spam: null } });
	});

	it("refuses bad questions, and says nothing of what the service answered", async () => {
		const log = vi.spyOn(console, "error").mockImplementation(() => {});
		for (const bad of [{ about: "" }, { questions: {} }, { questions: { "a b": { ask: "?" } } }, { questions: { a: { ask: "" } } }]) expect(await decide({}, { ...asked, ...bad } as never)).toMatchObject({ status: 400 });
		expect(await decide({}, { ...asked, about: "x".repeat(20_001) })).toMatchObject({ status: 413 });
		const env: DecideEnv = { DECIDE_URL: "https://ai.example/v1" };
		vi.stubGlobal("fetch", async () => new Response("secret", { status: 500 }));
		expect(await decide(env, asked)).toEqual({ error: "ai_unavailable", status: 502, message: "The AI is unavailable right now" });
		vi.stubGlobal("fetch", async () => Response.json({ choices: [] }));
		expect(await decide(env, asked)).toMatchObject({ error: "ai_unavailable" });
		expect(log.mock.calls).toEqual([["llm provider failed", "own decisions", "http_500"], ["llm provider failed", "own decisions", "bad_output"]]);
	});
});
