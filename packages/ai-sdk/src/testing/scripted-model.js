// The model of both fakes: the fake Coco AI of product tests (fake-ai-service.js) and the fake provider of local runs
// (workers/ai/scripts/fake-llm.mjs). POST /script [turn…] queues turns, each { toolCalls: [{ name, arguments }] } |
// { text } | { error, status }, optionally with delayMs. Without a queued turn it behaves like a simple model in an
// agentic search: it searches for the words of the request, then shows everything found and is done.

export const script = [];

function simpleTurn(messages) {
	const results = messages.filter((m) => m.role === "tool").map((m) => m.content);
	if (!results.length) {
		const user = messages.find((m) => m.role === "user").content.split("\n")[0];
		const asked = JSON.parse(user.slice(user.indexOf('"'), user.lastIndexOf('"') + 1));
		const keywords = asked.split(/\s+/).filter((w) => w && !w.includes(":")).slice(0, 5);
		return { toolCalls: [{ name: "search", arguments: { keywords } }] };
	}
	const refs = results.flatMap((r) => [...r.matchAll(/^(m\d+) \|/gm)].map((m) => m[1]));
	return { toolCalls: [{ name: "done", arguments: { results: refs.map((ref) => ({ ref })) } }] };
}

/** The next turn for a conversation, after its delay. Arguments are JSON text, as a provider sends them. */
export async function nextTurn(messages) {
	const turn = script.shift() ?? simpleTurn(messages);
	if (turn.delayMs) await new Promise((r) => setTimeout(r, turn.delayMs));
	if (turn.error) return { error: turn.error, status: turn.status ?? 502 };
	const toolCalls = (turn.toolCalls ?? []).map((c) => ({ name: c.name, arguments: typeof c.arguments === "string" ? c.arguments : JSON.stringify(c.arguments ?? {}) }));
	return { text: turn.text ?? "", toolCalls };
}
