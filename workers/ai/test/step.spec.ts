import { env } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { StepRequest } from "@coco/ai-sdk";
import { step } from "../src/step";

let userId = 50_000;
let fetchMock: ReturnType<typeof vi.fn>;
let errorSpy: ReturnType<typeof vi.spyOn>;
beforeEach(() => {
	userId++;
	fetchMock = vi.fn();
	vi.stubGlobal("fetch", fetchMock);
	errorSpy = vi.spyOn(console, "error").mockImplementation(() => {});
});
afterEach(() => vi.unstubAllGlobals());

const reply = (message: object) => Response.json({ choices: [{ message }] });
const call = (name: string, args: unknown, id = "abc") => ({ id, type: "function", function: { name, arguments: args } });
const req = (extra: Partial<StepRequest> = {}): StepRequest => ({
	userId,
	feature: "search",
	messages: [
		{ role: "system", content: "sys" },
		{ role: "user", content: "secret words" },
	],
	tools: [{ name: "search", description: "d", parameters: { type: "object", properties: {} } }],
	maxTokens: 100_000,
	...extra,
});
describe("step", () => {
	it("sends the history and tools in the OpenAI shape and returns the tool calls", async () => {
		fetchMock.mockImplementation(async () => reply({ content: null, tool_calls: [call("search", '{"keywords":["a"]}'), call("search", { keywords: ["b"] }, "")] }));
		const out = await step(env, req({
			toolChoice: { name: "search" },
			messages: [
				{ role: "system", content: "sys" },
				{ role: "assistant", content: "", toolCalls: [{ id: "call_1", name: "search", arguments: "{}" }] },
				{ role: "tool", toolCallId: "call_1", content: "nothing" },
			],
		}));
		expect(out).toEqual({ text: "", toolCalls: [{ id: "abc", name: "search", arguments: '{"keywords":["a"]}' }, { id: "call_1", name: "search", arguments: '{"keywords":["b"]}' }] });
		const [, init] = fetchMock.mock.calls[0];
		expect(init.headers["x-opencode-session"]).toMatch(/^coco-ai-search-[0-9a-f]{12}$/);
		const body = JSON.parse(init.body);
		expect(body).toMatchObject({ model: "deepseek-v4.1-flash", temperature: 0, reasoning_effort: "none", max_tokens: 4000, tool_choice: { type: "function", function: { name: "search" } } });
		expect(body.tools).toEqual([{ type: "function", function: { name: "search", description: "d", parameters: { type: "object", properties: {} } } }]);
		expect(body.messages).toEqual([
			{ role: "system", content: "sys" },
			{ role: "assistant", content: "", tool_calls: [{ id: "call_1", type: "function", function: { name: "search", arguments: "{}" } }] },
			{ role: "tool", tool_call_id: "call_1", content: "nothing" },
		]);
	});

	it("a failed call or an empty answer gives ai_unavailable and logs nothing of the conversation", async () => {
		for (const failure of [() => new Response("x", { status: 500 }), () => reply({ content: "" })]) {
			fetchMock.mockReset();
			fetchMock.mockImplementation(async () => failure());
			expect(await step(env, req())).toMatchObject({ error: "ai_unavailable", status: 502 });
			expect(fetchMock).toHaveBeenCalledTimes(1);
		}
		expect(JSON.stringify(errorSpy.mock.calls)).not.toContain("secret words");
	});

	it("lets work answer at more length than the others", async () => {
		fetchMock.mockImplementation(async () => reply({ content: "ok" }));
		await step(env, req({ feature: "work" }));
		expect(JSON.parse(fetchMock.mock.calls[0][1].body).max_tokens).toBe(16_000);
	});

	it("says apart that a key or the day's share is used up, and until when", async () => {
		fetchMock.mockImplementation(async () => new Response("x", { status: 429, headers: { "retry-after": "60" } }));
		const out = await step(env, req());
		expect(out).toMatchObject({ error: "ai_used_up", status: 429 });
		expect((out as { retryAt: number }).retryAt - Date.now()).toBeGreaterThan(50_000);
		const run = async () => { throw new Error("4006: you have used up your daily free allocation of 10,000 neurons"); };
		const free = (await step({ AI: { run } as never }, req())) as { error: string; retryAt: number };
		expect(free.error).toBe("ai_used_up");
		expect([free.retryAt % 86_400_000, free.retryAt > Date.now()]).toEqual([0, true]);
	});

	it("tells the tokens the provider counted", async () => {
		fetchMock.mockImplementation(async () => Response.json({ choices: [{ message: { content: "ok" } }], usage: { total_tokens: 1234 } }));
		expect(await step(env, req())).toEqual({ text: "ok", toolCalls: [], tokens: 1234 });
	});

	it("rejects bad and oversized requests without calling anyone", async () => {
		expect(await step(env, req({ messages: [] }))).toMatchObject({ error: "invalid_request" });
		expect(await step(env, req({ feature: "nope" as never }))).toMatchObject({ error: "invalid_request" });
		expect(await step(env, req({ messages: [{ role: "user", content: "x".repeat(800_001) }] }))).toMatchObject({ error: "too_large" });
		expect(fetchMock).not.toHaveBeenCalled();
	});
});
