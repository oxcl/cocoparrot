// One model turn of an agent loop (the loop runs in the product, `runAgent` of @coco/ai-sdk): one LLM call with
// OpenAI tool calling. What a run may cost is the loop's limit (`totalTokens`); message content is never logged or stored.
import type { AiError, ChatMessage, StepRequest, StepResult, ToolCall } from "@coco/ai-sdk";
import { ProviderError } from "./call";
import { complete, LlmUnavailableError, sessionId, type LlmEnv } from "./llm";
import { MAX_STEP_CHARS, MAX_STEP_TOOLS, STEP } from "./limits";

const fail = (error: AiError["error"], status: AiError["status"], message?: string): AiError => ({ error, status, ...(message ? { message } : {}) });

/** The history in the OpenAI chat-completions shape, which the provider speaks. */
function wire(m: ChatMessage): object {
	if (m.role === "tool") return { role: "tool", tool_call_id: m.toolCallId, content: m.content };
	if (m.role === "assistant" && m.toolCalls?.length)
		return { role: "assistant", content: m.content, tool_calls: m.toolCalls.map((c) => ({ id: c.id, type: "function", function: { name: c.name, arguments: c.arguments } })) };
	return { role: m.role, content: m.content };
}

function answer(message: any, tokens?: number): StepResult {
	const text = typeof message?.content === "string" ? message.content : "";
	const toolCalls: ToolCall[] = (Array.isArray(message?.tool_calls) ? message.tool_calls : []).flatMap((c: any, i: number) => {
		const name = c?.function?.name;
		const args = c?.function?.arguments;
		if (typeof name !== "string" || !name) return [];
		return [{ id: typeof c.id === "string" && c.id ? c.id : `call_${i}`, name, arguments: typeof args === "string" ? args : JSON.stringify(args ?? {}) }];
	});
	if (!text.trim() && !toolCalls.length) throw new ProviderError("empty");
	return { text, toolCalls, ...(tokens ? { tokens } : {}) };
}

const sizeOf = (calls: ToolCall[] | undefined) => (calls ?? []).reduce((n, c) => n + c.name.length + c.arguments.length, 0);

export async function step(env: LlmEnv, req: StepRequest): Promise<StepResult | AiError> {
	if (!Object.hasOwn(STEP, req?.feature) || !Array.isArray(req.messages) || !req.messages.length || !Array.isArray(req.tools) || !(req.maxTokens > 0))
		return fail("invalid_request", 400, "Bad step request");
	if (req.tools.length > MAX_STEP_TOOLS) return fail("too_large", 413, "Too many tools");
	const prompt =
		req.messages.reduce((n, m) => n + m.content.length + (m.role === "assistant" ? sizeOf(m.toolCalls) : 0), 0) + JSON.stringify(req.tools).length;
	if (prompt > MAX_STEP_CHARS) return fail("too_large", 413, "The conversation is too long");
	const { maxTokens, timeoutMs } = STEP[req.feature];
	const choice = req.toolChoice ?? "auto";
	const request = {
		messages: req.messages.map(wire),
		...(req.tools.length
			? {
					tools: req.tools.map((t) => ({ type: "function" as const, function: { name: t.name, description: t.description, parameters: t.parameters } })),
					tool_choice: typeof choice === "string" ? choice : { type: "function" as const, function: { name: choice.name } },
				}
			: {}),
		maxTokens: Math.min(maxTokens, Math.floor(req.maxTokens)),
	};
	try {
		const session = await sessionId(req.feature, req.userId);
		return (await complete(env, { session, timeoutMs }, request, answer)).value;
	} catch (e) {
		if (!(e instanceof LlmUnavailableError)) console.error("step failed", e instanceof Error ? e.name : "unknown");
		return fail("ai_unavailable", 502, e instanceof LlmUnavailableError ? e.message : new LlmUnavailableError().message);
	}
}
