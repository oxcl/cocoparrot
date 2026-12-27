import { env } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { StepRequest } from "@coco/ai-sdk";
import { providerOf, type LlmEnv } from "../src/llm";
import { step } from "../src/step";

afterEach(() => vi.unstubAllGlobals());

const req: StepRequest = {
	userId: 1,
	feature: "search",
	messages: [{ role: "user", content: "hi" }],
	tools: ["search", "finish"].map((name) => ({ name, description: name, parameters: { type: "object", properties: {} } })),
	toolChoice: { name: "finish" },
	maxTokens: 500,
};
const answer = { choices: [{ message: { content: null, tool_calls: [{ id: "a", type: "function", function: { name: "finish", arguments: "{}" } }] } }], usage: { total_tokens: 9 } };
const said = { text: "", toolCalls: [{ id: "a", name: "finish", arguments: "{}" }], tokens: 9 };

describe("whom to ask", () => {
	it("the person's choice before OpenCode, and Workers AI without either", () => {
		expect(providerOf({})?.name).toBe("workers-ai");
		expect(providerOf({ OPENCODE_API_KEY: "k", AI_URL: "" })?.name).toBe("opencode-go");
		expect(providerOf({ OPENCODE_API_KEY: "k", AI_URL: "off" })).toBeNull();
		expect(providerOf({ OPENCODE_API_KEY: "k", AI_URL: "cloudflare" })?.name).toBe("workers-ai");
		expect(providerOf({ OPENCODE_API_KEY: "k", AI_URL: "chatgpt" })?.name).toBe("chatgpt");
		for (const AI_URL of ["https://ai.example/v1", "https://ai.example/v1/", "https://ai.example/v1/chat/completions"])
			expect(providerOf({ OPENCODE_API_KEY: "k", AI_URL, AI_MODEL: "m", AI_KEY: "own" })).toMatchObject({ url: "https://ai.example/v1/chat/completions", model: "m", key: "own" });
	});

	it("asks the person's own service with nothing it might not know", async () => {
		const fetchMock = vi.fn(async (_url: string, _init: RequestInit) => Response.json(answer));
		vi.stubGlobal("fetch", fetchMock);
		const own = { ...env, AI_URL: "https://ai.example/v1", AI_MODEL: "m", AI_KEY: "own" } as LlmEnv;
		expect(await step(own, req)).toEqual(said);
		const [url, init] = fetchMock.mock.calls[0];
		expect(url).toBe("https://ai.example/v1/chat/completions");
		expect(new Headers(init.headers).get("authorization")).toBe("Bearer own");
		expect(Object.keys(JSON.parse(init.body as string)).sort()).toEqual(["max_tokens", "messages", "model", "tool_choice", "tools"]);
		await step({ ...own, AI_KEY: undefined }, req);
		expect(new Headers(fetchMock.mock.calls[1][1].headers).get("authorization")).toBeNull();
		await step({ ...own, AI_URL: "https://api.openai.com/v1" }, req);
		expect(JSON.parse(fetchMock.mock.calls[2][1].body as string)).toMatchObject({ max_completion_tokens: 500 });
	});

	it("asks Workers AI, with only the tool it has to call", async () => {
		const run = vi.fn(async (..._: unknown[]) => answer);
		expect(await step({ AI: { run } as never }, req)).toEqual(said);
		expect(run.mock.calls[0]).toMatchObject(["@cf/google/gemma-4-26b-a4b-it", { tool_choice: "required", max_completion_tokens: 500, tools: [{ function: { name: "finish" } }] }, {}]);
		expect((run.mock.calls[0][1] as { tools: unknown[] }).tools).toHaveLength(1);
	});

	it("what Workers AI says when it refuses isn't logged", async () => {
		const log = vi.spyOn(console, "error").mockImplementation(() => {});
		const run = async () => { throw new Error("4006: you have used up your daily share: hi"); };
		expect(await step({ AI: { run } as never }, req)).toMatchObject({ error: "ai_used_up" });
		expect(await step({ AI: { run: async () => { throw new Error("5007: hi"); } } as never }, req)).toMatchObject({ error: "ai_unavailable" });
		expect(log.mock.calls).toEqual([["llm provider failed", "workers-ai", "limit"], ["llm provider failed", "workers-ai", "workers_ai"]]);
		log.mockRestore();
	});
});
