// A scripted model: each turn is a list of [name, arguments] calls, a text, or a StepResult / AiError as is.
import type { AgentStep } from "../src/agent";
import type { AiError, StepRequest, StepResult } from "../src/types";

export type Turn = string | [name: string, args: unknown][] | AiError | ((req: Request) => Turn | Promise<Turn>);
export type Request = Parameters<AgentStep>[0];

export function scripted(...turns: Turn[]) {
	const requests: Request[] = [];
	const step: AgentStep = async (req) => {
		requests.push(req);
		let turn = turns.shift() ?? "nothing left in the script";
		while (typeof turn === "function") turn = await turn(req);
		if (typeof turn === "string") return { text: turn, toolCalls: [] };
		if (!Array.isArray(turn)) return turn;
		return {
			text: "",
			toolCalls: turn.map(([name, args], i) => ({ id: `p${i}`, name, arguments: typeof args === "string" ? args : JSON.stringify(args) })),
		} satisfies StepResult;
	};
	return { step, requests };
}

/** The tool answers of a request's history, newest last. */
export const answers = (req: Request) => req.messages.flatMap((m) => (m.role === "tool" ? [m.content] : []));

/** Every assistant call is answered by exactly one tool message, in order, and its arguments are valid JSON. */
export function validHistory(messages: StepRequest["messages"]): boolean {
	const open: string[] = [];
	for (const m of messages) {
		if (m.role === "tool") {
			if (open.shift() !== m.toolCallId) return false;
			continue;
		}
		if (open.length) return false;
		if (m.role === "assistant")
			for (const c of m.toolCalls ?? []) {
				JSON.parse(c.arguments);
				if (!/^[a-zA-Z0-9_-]+$/.test(c.name)) return false;
				open.push(c.id);
			}
	}
	return !open.length;
}
