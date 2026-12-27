/**
 * A tool-calling loop for a model that can't be relied on: calls written as text, broken JSON, wrong types, unknown
 * tools, repeats and chatter are all answered instead of crashing, and the run always ends within its limits, with the
 * finish tool's value or a clean error. It knows nothing about what the tools do (docs/ai/API.md, "Agent loop").
 */
import { findJson, readJson } from "./lenient-json";
import { isAiError, type AiError, type ChatMessage, type StepRequest, type StepResult, type ToolCall, type ToolSpec } from "./types";

export type Parsed<T> = { ok: true; value: T } | { ok: false; error: string };

interface ToolBase extends ToolSpec {
	/** Argument names that tell this tool apart, for a model that writes the arguments without the tool's name. */
	bareKeys?: readonly string[];
}

export interface AgentTool<A = unknown> extends ToolBase {
	/** Its answer tells the model nothing new: it may be called together with the finish tool, and until the very end. */
	aside?: boolean;
	/** Checks and coerces the arguments; the error is told to the model. */
	parse(args: Record<string, unknown>): Parsed<A>;
	/** The tool's answer, as the model reads it. */
	run(value: A, signal: AbortSignal): Promise<string>;
}

export interface FinishTool<T> extends ToolBase {
	/** `final`: there is no further attempt, so accept whatever can be used instead of explaining what is wrong. It may do what finishing means, and say what kept it from that. */
	parse(args: Record<string, unknown>, attempt: { final: boolean }): Parsed<T> | Promise<Parsed<T>>;
}

export type AgentError = "ai_off" | "ai_unavailable" | "ai_used_up" | "ai_failed" | "ai_timeout" | "aborted";
export type AgentResult<T> = { ok: true; value: T } | { ok: false; error: AgentError; /** With `ai_used_up`, as in AiError. */ retryAt?: number };

/** The tools that start together in one round, without `aside` ones. */
export interface AgentRound {
	/** 1 for the first round with tools. */
	step: number;
	/** `value`: the checked arguments. */
	calls: { name: string; value: unknown }[];
}

export type AgentStep = (req: Pick<StepRequest, "messages" | "tools" | "toolChoice" | "maxTokens">) => Promise<StepResult | AiError>;

export interface AgentOptions<T> {
	step: AgentStep;
	system: string;
	user: string;
	tools: AgentTool<any>[];
	finish: FinishTool<T>;
	/** How often a finish that isn't accepted may be put right. */
	finishTries?: number;
	/** A plain text answer ends the run when this says so (as if the finish tool was called without arguments). */
	enough?: () => boolean;
	/** Model turns. */
	maxSteps?: number;
	/** Wall clock for the whole run. */
	timeoutMs?: number;
	/** When less than this is left, only finishing is offered. */
	finishReserveMs?: number;
	maxTokens?: number;
	/** Tokens of the whole run, prompt and completion of every turn: a turn sends the whole history again. */
	totalTokens?: number;
	signal?: AbortSignal;
	onRound?: (round: AgentRound) => void;
}

const MAX_NUDGES = 2;
/** Turns kept back at the end for finishing, including a retry. */
const FINISH_TURNS = 2;
/** Characters a token is taken for until the provider has said how many there were. */
const CHARS_PER_TOKEN = 3;
/** What a round's answers may always have, however little is left. */
const MIN_OUTPUT = 2000;

export async function runAgent<T>(options: AgentOptions<T>): Promise<AgentResult<T>> {
	const { tools, finish, finishTries = 2, maxSteps = 16, timeoutMs = 90_000, finishReserveMs = 20_000, maxTokens = 1500, totalTokens = 200_000 } = options;
	const deadline = Date.now() + timeoutMs;
	const stop = new AbortController();
	const aborted = () => options.signal?.aborted === true;
	let timer: ReturnType<typeof setTimeout> | undefined;
	const onAbort = () => stop.abort();
	options.signal?.addEventListener("abort", onAbort);
	const stopped = new Promise<never>((_, reject) => {
		timer = setTimeout(() => stop.abort(), timeoutMs);
		stop.signal.addEventListener("abort", () => reject(new Stopped()));
	});
	stopped.catch(() => {});
	/** `work`, unless the run is over first (nothing new is started then). */
	const within = <R>(work: () => Promise<R>): Promise<R> => {
		if (stop.signal.aborted || aborted() || Date.now() >= deadline) return Promise.reject(new Stopped());
		return Promise.race([work(), stopped]);
	};

	const messages: ChatMessage[] = [
		{ role: "system", content: options.system },
		{ role: "user", content: options.user },
	];
	const names = new Set([...tools.map((t) => t.name), finish.name]);
	const seen = new Set<string>();
	let nudges = 0;
	/** Whether a tool call may be demanded; off once a provider refused that. */
	let forcing = true;
	let badFinishes = 0;
	let rounds = 0;
	let ids = 0;
	let spent = 0;
	let charsPerToken = CHARS_PER_TOKEN;
	const schemas = JSON.stringify([...tools, finish].map((t) => [t.name, t.description, t.parameters])).length;
	const size = () => messages.reduce((n, m) => n + m.content.length + (m.role === "assistant" ? sizeOf(m.toolCalls ?? []) : 0), schemas);
	/** What the next turn costs at most. */
	const nextTurn = () => size() / charsPerToken + maxTokens;

	try {
		for (let turn = 1; turn <= maxSteps; turn++) {
			if (spent + nextTurn() > totalTokens) return { ok: false, error: "ai_failed" };
			// The turn after this one has to fit too, unless this one finishes.
			const mustFinish = turn > maxSteps - FINISH_TURNS || deadline - Date.now() < finishReserveMs || spent + 2 * nextTurn() > totalTokens;
			const offered = mustFinish ? [finish] : [...tools, finish];
			const ask = (toolChoice: StepRequest["toolChoice"]) =>
				within(() =>
					options.step({
						messages: [...messages],
						tools: offered.map((t) => ({ name: t.name, description: t.description, parameters: t.parameters })),
						toolChoice,
						maxTokens,
					}),
				);
			let reply = await ask(!forcing ? "auto" : mustFinish ? { name: finish.name } : nudges ? "required" : "auto");
			// Some models refuse a forced call. What was found so far is worth one try without forcing.
			if (isAiError(reply) && reply.error === "ai_unavailable" && forcing && (mustFinish || nudges)) {
				forcing = false;
				reply = await ask("auto");
			}
			if (isAiError(reply)) {
				const { error, retryAt } = reply;
				return { ok: false, error: error === "ai_off" || error === "ai_unavailable" || error === "ai_used_up" ? error : "ai_failed", ...(retryAt ? { retryAt } : {}) };
			}

			const cost = reply.tokens ?? (size() + reply.text.length + sizeOf(reply.toolCalls)) / charsPerToken;
			spent += cost;
			if (reply.tokens) charsPerToken = Math.min(CHARS_PER_TOKEN + 1, Math.max(1, size() / reply.tokens));

			const calls = reply.toolCalls.length ? reply.toolCalls : callsInText(reply.text, names, [...tools, finish]);
			if (!calls.length && options.enough?.()) {
				const parsed = await finish.parse({}, { final: true });
				if (parsed.ok) return { ok: true, value: parsed.value };
			}
			if (!calls.length) {
				if (++nudges > MAX_NUDGES) return { ok: false, error: "ai_failed" };
				messages.push({ role: "assistant", content: reply.text.slice(0, 2000) || "(no answer)" });
				messages.push({
					role: "user",
					content: `Plain text is not shown to anyone. Reply with a tool call: ${offered.map((t) => t.name).join(", ")}. Call ${finish.name} when you are done.`,
				});
				continue;
			}

			// The history gets our own ids, known names and valid JSON, whatever the model wrote, so any provider accepts it.
			const prepared = calls.map((call) => {
				const name = toolName(call.name, names);
				return { id: `call_${++ids}`, name, args: readArguments(call.arguments) };
			});
			messages.push({
				role: "assistant",
				content: "",
				toolCalls: prepared.map((p): ToolCall => ({ id: p.id, name: p.name, arguments: JSON.stringify(p.args.ok ? p.args.value : {}) })),
			});
			// Every call is answered, in order: at once when it can't run, else when all that run together are done.
			const answers: (string | Promise<string>)[] = prepared.map(() => "");
			const starts: { name: string; value: unknown; aside: boolean; at: number; run: () => Promise<string> }[] = [];
			for (const [at, call] of prepared.entries()) {
				if (call.name === finish.name) continue;
				const tool = tools.find((t) => t.name === call.name);
				if (!tool) {
					answers[at] = `There is no tool "${call.name}". The tools are: ${offered.map((t) => t.name).join(", ")}.`;
					continue;
				}
				if (mustFinish && !tool.aside) {
					answers[at] = `${tool.name} can't be used any more. Call ${finish.name} now with what you have found.`;
					continue;
				}
				if (!call.args.ok) {
					answers[at] = call.args.error;
					continue;
				}
				const parsed = tool.parse(call.args.value);
				if (!parsed.ok) {
					answers[at] = `${tool.name}: ${parsed.error}`;
					continue;
				}
				const key = `${tool.name} ${canonical(parsed.value)}`;
				if (seen.has(key)) {
					answers[at] = `You already made exactly this ${tool.name} call; its answer is above. Try something different or call ${finish.name}.`;
					continue;
				}
				seen.add(key);
				starts.push({ name: tool.name, value: parsed.value, aside: tool.aside === true, at, run: () => tool.run(parsed.value, stop.signal) });
			}
			const round = starts.filter((s) => !s.aside);
			if (round.length) options.onRound?.({ step: ++rounds, calls: round.map(({ name, value }) => ({ name, value })) });
			for (const { name, at, run } of starts)
				answers[at] = within(run).catch((e) => {
					if (e instanceof Stopped) throw e;
					console.error("agent tool failed", name, e instanceof Error ? e.name : "unknown");
					return `${name} failed. Try something else or call ${finish.name}.`;
				});
			const outputs = await Promise.all(answers);

			let finishFailed = false;
			for (const [at, call] of prepared.entries()) {
				if (call.name !== finish.name) continue;
				if (round.length) {
					outputs[at] = `${finish.name} was not accepted: first look at the answers of the other calls you made with it.`;
					continue;
				}
				const final = badFinishes >= finishTries || turn === maxSteps;
				const parsed = call.args.ok ? await finish.parse(call.args.value, { final }) : call.args;
				if (parsed.ok) return { ok: true, value: parsed.value };
				if (final) return { ok: false, error: "ai_failed" };
				finishFailed = true;
				outputs[at] = `${finish.name} was not accepted: ${parsed.error}`;
			}
			// Kept so short that a few more turns, which all send it again, fit into the run's tokens.
			const left = totalTokens - spent;
			const room = Math.max((left / 3) * charsPerToken - size(), Math.min(MIN_OUTPUT, (left - maxTokens) * charsPerToken - size()), 0);
			for (const [at, content] of fit(outputs, room).entries()) messages.push({ role: "tool", toolCallId: prepared[at]!.id, content });
			if (finishFailed) badFinishes++;
		}
		return { ok: false, error: "ai_failed" };
	} catch (e) {
		if (e instanceof Stopped) return { ok: false, error: aborted() ? "aborted" : "ai_timeout" };
		console.error("agent run failed", e instanceof Error ? e.name : "unknown");
		return { ok: false, error: "ai_failed" };
	} finally {
		if (timer !== undefined) clearTimeout(timer);
		options.signal?.removeEventListener("abort", onAbort);
	}
}

class Stopped extends Error {}

const sizeOf = (calls: ToolCall[]) => calls.reduce((n, c) => n + c.name.length + c.arguments.length, 0);

/** The texts cut so that together they have at most `room` characters; short ones stay whole. */
function fit(texts: string[], room: number): string[] {
	const out = [...texts];
	const byLength = [...texts.keys()].sort((a, b) => texts[a]!.length - texts[b]!.length);
	for (const [n, at] of byLength.entries()) {
		const share = Math.floor(room / (byLength.length - n));
		if (out[at]!.length > share) out[at] = `${out[at]!.slice(0, share)}\n… (cut)`;
		room -= Math.min(out[at]!.length, share);
	}
	return out;
}

/** "functions.Search" → "search"; anything else is made a legal function name. */
function toolName(written: string, names: Set<string>): string {
	const plain = written.trim().replace(/^(functions?|tools?)[.:]/i, "").toLowerCase();
	return names.has(plain) ? plain : plain.replace(/[^a-z0-9_-]/g, "_").slice(0, 64) || "unknown";
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

function readArguments(raw: string): Parsed<Record<string, unknown>> {
	if (!raw.trim()) return { ok: true, value: {} };
	try {
		let value: unknown = readJson(raw.replace(/^\s*```[a-z]*/i, "")).value;
		if (Array.isArray(value) && value.length === 1) value = value[0];
		if (isObject(value)) return { ok: true, value };
		return { ok: false, error: 'The arguments must be a JSON object like {"name": value}.' };
	} catch (e) {
		// Arguments that are a JSON string holding the object.
		try {
			const inner: unknown = JSON.parse(raw);
			if (typeof inner === "string" && inner.trim().startsWith("{")) return readArguments(inner);
		} catch {
			// report the first problem
		}
		return { ok: false, error: `The arguments are not valid JSON: ${(e as Error).message}. Write them again as one JSON object.` };
	}
}

/** Tool calls a model wrote into its text instead of making them. */
export function callsInText(text: string, names: Set<string>, tools: readonly ToolBase[]): ToolCall[] {
	const calls: ToolCall[] = [];
	const add = (name: string, args: unknown) => calls.push({ id: "", name, arguments: typeof args === "string" ? args : JSON.stringify(args ?? {}) });
	const known = (name: unknown): name is string => typeof name === "string" && names.has(toolName(name, names));
	const visit = (value: unknown, before: string) => {
		if (Array.isArray(value)) return value.forEach((v) => visit(v, ""));
		if (!isObject(value)) return;
		if (Array.isArray(value.tool_calls)) return visit(value.tool_calls, "");
		if (isObject(value.function)) return visit(value.function, "");
		const name = [value.name, value.tool, value.tool_name, value.action, value.function].find(known);
		if (name) {
			const args = value.arguments ?? value.args ?? value.parameters ?? value.input ?? value.action_input;
			const { name: _n, tool: _t, tool_name: _tn, action: _a, function: _f, ...rest } = value;
			return add(name, args ?? rest);
		}
		const keys = Object.keys(value);
		if (keys.length === 1 && known(keys[0])) return add(keys[0]!, value[keys[0]!]);
		// `search {…}`, `search({…})`, or the arguments of a tool that only one tool takes.
		const word = /([A-Za-z_.]+)\s*[(:]?\s*(?:```[a-z]*\s*)?$/.exec(before)?.[1];
		if (known(word)) return add(word, value);
		const tool = tools.find((t) => t.bareKeys?.some((k) => k in value));
		if (tool) add(tool.name, value);
	};
	for (const { value, start } of findJson(text.slice(0, 20_000))) visit(value, text.slice(Math.max(0, start - 60), start));
	return calls;
}

/** JSON with sorted keys: two calls with the same arguments give the same string. */
function canonical(value: unknown): string {
	if (Array.isArray(value)) return `[${value.map(canonical).join(",")}]`;
	if (isObject(value)) return `{${Object.keys(value).sort().map((k) => `${JSON.stringify(k)}:${canonical(value[k])}`).join(",")}}`;
	return JSON.stringify(value) ?? "null";
}
