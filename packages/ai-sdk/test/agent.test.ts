import { afterEach, describe, expect, it, vi } from "vitest";
import { runAgent, type AgentTool, type FinishTool } from "../src/agent";
import { findJson, readJson } from "../src/lenient-json";
import { answers, scripted, validHistory, type Turn } from "./script";

vi.spyOn(console, "error").mockImplementation(() => {});
afterEach(() => vi.useRealTimers());

const ran: unknown[] = [];
const look: AgentTool<{ n: number }> = {
	name: "look",
	description: "look",
	parameters: { type: "object" },
	bareKeys: ["n"],
	parse: (a) => {
		const n = Number(a.n);
		return Number.isFinite(n) ? { ok: true, value: { n } } : { ok: false, error: "n must be a number" };
	},
	run: async (v) => {
		ran.push(v.n);
		return `saw ${v.n}`;
	},
};
const done: FinishTool<string> = {
	name: "done",
	description: "done",
	parameters: { type: "object" },
	bareKeys: ["answer"],
	parse: (a, { final }) => (typeof a.answer === "string" ? { ok: true, value: a.answer } : final ? { ok: false, error: "still wrong" } : { ok: false, error: "answer must be a string" }),
};
const run = (turns: Turn[], options: Partial<Parameters<typeof runAgent<string>>[0]> = {}) => {
	ran.length = 0;
	const model = scripted(...turns);
	return { model, result: runAgent<string>({ step: model.step, system: "s", user: "u", tools: [look], finish: done, ...options }) };
};
const finish: Turn = [["done", { answer: "yes" }]];

describe("runAgent", () => {
	it("runs tools and ends with the finish tool's value, telling the rounds", async () => {
		const events: unknown[] = [];
		const { model, result } = run([[["look", { n: 1 }]], finish], { onRound: (e) => events.push(e) });
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(events).toEqual([{ step: 1, calls: [{ name: "look", value: { n: 1 } }] }]);
		expect(answers(model.requests[1]!)[0]).toBe("saw 1");
		expect(model.requests[0]!.tools.map((t) => t.name)).toEqual(["look", "done"]);
		expect(model.requests[0]!.toolChoice).toBe("auto");
	});

	it.each([
		["bare JSON", '{"name": "look", "arguments": {"n": 7}}'],
		["a code fence with prose", 'Sure! I will search.\n```json\n{"tool": "look", "arguments": {"n": 7}}\n```\nThen I answer.'],
		["a tool_call tag", '<tool_call>{"name":"look","parameters":{"n":7}}</tool_call>'],
		["function syntax", "look({'n': 7,})"],
		["name then object", 'look {"n": 7}'],
		["tool_calls array", '{"tool_calls":[{"function":{"name":"look","arguments":"{\\"n\\": 7}"}}]}'],
		["a single key", '{"look": {"n": 7}}'],
		["just the arguments", 'I call {n: 7}'],
	])("accepts a call written as text: %s", async (_how, text) => {
		const { model, result } = run([text, finish]);
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(ran).toEqual([7]);
		expect(validHistory(model.requests[1]!.messages)).toBe(true);
	});

	it("repairs broken arguments, and says what is wrong when it can't", async () => {
		const { model, result } = run([[["look", "{'n': 4, // four\n}"]], [["look", "n is five"]], [["look", '{"n": {"a" 1}}']], [["look", '"{\\"n\\": 6}"']], finish]);
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(ran).toEqual([4, 6]);
		expect(answers(model.requests[2]!).at(-1)).toContain("not valid JSON");
		expect(answers(model.requests[3]!).at(-1)).toContain('Expected : after "a"');
		expect(validHistory(model.requests.at(-1)!.messages)).toBe(true);
	});

	it("answers unknown tools, wrong types and extra fields without crashing", async () => {
		const { model, result } = run([[["delete everything!", {}]], [["functions.Look", { n: "5", extra: true }]], [["look", { n: "five" }]], [["look", [1, 2]]], finish]);
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(ran).toEqual([5]);
		expect(answers(model.requests[1]!)[0]).toContain('There is no tool "delete_everything_"');
		expect(answers(model.requests[3]!).at(-1)).toBe("look: n must be a number");
		expect(answers(model.requests[4]!).at(-1)).toContain("must be a JSON object");
		expect(validHistory(model.requests.at(-1)!.messages)).toBe(true);
	});

	it("nudges plain text at most twice", async () => {
		const ok = run(["Let me think", "Thinking", finish]);
		expect(await ok.result).toEqual({ ok: true, value: "yes" });
		expect(ok.model.requests[1]!.toolChoice).toBe("required");
		expect(ok.model.requests[1]!.messages.at(-1)).toMatchObject({ role: "user" });
		const no = run(["a", "b", "c", finish]);
		expect(await no.result).toEqual({ ok: false, error: "ai_failed" });
		expect(no.model.requests).toHaveLength(3);
	});

	it("doesn't run the same call again", async () => {
		const { model, result } = run([[["look", { n: 1 }]], [["look", { n: "1" }]], finish]);
		await result;
		expect(ran).toEqual([1]);
		expect(answers(model.requests[2]!).at(-1)).toContain("already made exactly this look call");
	});

	it("runs all calls of a turn at the same time and answers each in its place", async () => {
		const waiting: (() => void)[] = [];
		const slow: AgentTool<{ n: number }> = {
			...look,
			run: async ({ n }) => {
				await new Promise<void>((go) => (waiting.push(go), waiting.length === 12 && waiting.reverse().forEach((f) => f())));
				return `saw ${n}`;
			},
		};
		const rounds: unknown[] = [];
		const { model, result } = run([[...Array.from({ length: 12 }, (_, n) => ["look", { n }] as [string, unknown]), ["look", { n: "x" }], ["look", { n: 3 }]], finish], { tools: [slow], onRound: (r) => rounds.push(r.calls.length) });
		expect(await result).toEqual({ ok: true, value: "yes" });
		const given = answers(model.requests[1]!);
		expect(given.slice(0, 13)).toEqual([...Array.from({ length: 12 }, (_, n) => `saw ${n}`), "look: n must be a number"]);
		expect(given[13]).toContain("already made exactly this");
		expect(rounds).toEqual([12]);
		expect(validHistory(model.requests[1]!.messages)).toBe(true);
	});

	it("doesn't finish before the answers of the same turn were seen, except those that tell nothing", async () => {
		const aside: AgentTool<{ n: number }> = { ...look, name: "tell", aside: true };
		const early = run([[["done", { answer: "guess" }], ["look", { n: 1 }]], finish], { tools: [look, aside] });
		expect(await early.result).toEqual({ ok: true, value: "yes" });
		expect(answers(early.model.requests[1]!)).toEqual([expect.stringContaining("first look at the answers"), "saw 1"]);
		const told = run([[["done", { answer: "yes" }], ["tell", { n: 2 }]]], { tools: [look, aside] });
		expect(await told.result).toEqual({ ok: true, value: "yes" });
		expect(ran).toEqual([2]);
		// also when only finishing is offered
		const last = run([[["tell", { n: 3 }], ["look", { n: 4 }]], finish], { tools: [look, aside], maxSteps: 2 });
		expect(await last.result).toEqual({ ok: true, value: "yes" });
		expect(ran).toEqual([3]);
	});

	it("takes a plain text answer as the end when there is enough", async () => {
		const { result, model } = run(["That's all."], { enough: () => true, finish: { ...done, parse: () => ({ ok: true, value: "text" }) } });
		expect(await result).toEqual({ ok: true, value: "text" });
		expect(model.requests).toHaveLength(1);
	});

	it("stays within the tokens of the whole run: answers are cut, then only finishing is offered", async () => {
		let spent = 0;
		let n = 0;
		const sizes: number[] = [];
		const cost = (messages: { content: string }[]) => messages.reduce((a, m) => a + m.content.length, 0) / 2 + 100;
		const { model, result } = run(["unused"], {
			totalTokens: 50_000,
			tools: [{ ...look, run: async () => "x".repeat(200_000) }],
			step: async (req) => {
				const tokens = cost(req.messages);
				spent += tokens;
				sizes.push(tokens);
				const forced = req.tools.length === 1;
				return { text: "", tokens, toolCalls: [{ id: "a", name: forced ? "done" : "look", arguments: JSON.stringify(forced ? { answer: "yes" } : { n: n++ }) }] };
			},
		});
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(model.requests).toHaveLength(0);
		expect(sizes.length).toBeGreaterThanOrEqual(3);
		expect(spent).toBeLessThanOrEqual(50_000);
	});

	it("asks without forcing when a provider refuses a forced call, and then never forces again", async () => {
		const refused: Turn = { error: "ai_unavailable", status: 502 };
		const { model, result } = run([refused, [["done", {}]], finish], { maxSteps: 2 });
		expect(await result).toEqual({ ok: true, value: "yes" });
		expect(model.requests.map((r) => r.toolChoice)).toEqual([{ name: "done" }, "auto", "auto"]);
		const down = run([refused, refused, finish], { maxSteps: 2 });
		expect(await down.result).toEqual({ ok: false, error: "ai_unavailable" });
		expect(down.model.requests).toHaveLength(2);
	});

	it("explains a bad finish and retries at most twice", async () => {
		const ok = run([[["done", {}]], [["done", "{"]], finish]);
		expect(await ok.result).toEqual({ ok: true, value: "yes" });
		expect(answers(ok.model.requests[1]!)[0]).toBe("done was not accepted: answer must be a string");
		const no = run([[["done", {}]], [["done", {}]], [["done", {}]], finish]);
		expect(await no.result).toEqual({ ok: false, error: "ai_failed" });
		expect(no.model.requests).toHaveLength(3);
	});

	it("always ends within its steps", async () => {
		let n = 0;
		const forever: Turn = () => [["nope", { n: n++ }]];
		const { model, result } = run(Array.from({ length: 100 }, () => forever), { maxSteps: 8 });
		expect(await result).toEqual({ ok: false, error: "ai_failed" });
		expect(model.requests).toHaveLength(8);
		expect(model.requests[6]!.toolChoice).toEqual({ name: "done" });
	});

	it("always ends within its time, also when the model or a tool hangs", async () => {
		vi.useFakeTimers();
		const hang: Turn = () => new Promise<Turn>(() => {});
		const slowModel = run([hang], { timeoutMs: 1000 });
		await vi.advanceTimersByTimeAsync(1001);
		expect(await slowModel.result).toEqual({ ok: false, error: "ai_timeout" });
		const slowTool = run([[["look", { n: 1 }]], finish], { timeoutMs: 1000, finishReserveMs: 0, tools: [{ ...look, run: () => new Promise<string>(() => {}) }] });
		await vi.advanceTimersByTimeAsync(1001);
		expect(await slowTool.result).toEqual({ ok: false, error: "ai_timeout" });
		expect(slowTool.model.requests).toHaveLength(1);
	});

	it("forces the finish when little time is left", async () => {
		const { model, result } = run([finish], { timeoutMs: 5000, finishReserveMs: 10_000 });
		await result;
		expect(model.requests[0]!.toolChoice).toEqual({ name: "done" });
	});

	it("stops asking the model once aborted", async () => {
		const stop = new AbortController();
		const { model, result } = run([[["look", { n: 1 }]], finish], {
			signal: stop.signal,
			onRound: () => stop.abort(),
		});
		expect(await result).toEqual({ ok: false, error: "aborted" });
		expect(model.requests).toHaveLength(1);
		expect(ran).toEqual([]);
	});

	it("passes on that the model is unavailable, and survives a failing tool or model", async () => {
		expect(await run([{ error: "ai_unavailable", status: 502 }]).result).toEqual({ ok: false, error: "ai_unavailable" });
		expect(await run([{ error: "too_large", status: 413 }]).result).toEqual({ ok: false, error: "ai_failed" });
		expect(await run([() => Promise.reject(new Error("rpc"))]).result).toEqual({ ok: false, error: "ai_failed" });
		const broken = run([[["look", { n: 1 }]], finish], { tools: [{ ...look, run: () => Promise.reject(new Error("db")) }] });
		expect(await broken.result).toEqual({ ok: true, value: "yes" });
		expect(answers(broken.model.requests[1]!)[0]).toContain("look failed");
	});
});

describe("lenient JSON", () => {
	it("reads what models write", () => {
		expect(readJson("{a: 'x', \"b\": [1, 2,], c: True, d: None, e: word}").value).toEqual({ a: "x", b: [1, 2], c: true, d: null, e: "word" });
		expect(readJson('{“a”: “he said "hi"”}').value).toEqual({ a: 'he said "hi"' });
		expect(readJson('{“a": "b"}').value).toEqual({ a: "b" });
		expect(readJson('{"a": "line\nbreak \\u00e9"}').value).toEqual({ a: "line\nbreak é" });
		// forgotten closing brackets are fine; a value cut in half is not ("m1" may have been "m12")
		expect(readJson('{"results": [{"ref": "m1"}, {"ref": "m2", "all": true').value).toEqual({ results: [{ ref: "m1" }, { ref: "m2", all: true }] });
		for (const cut of ['{"results":[{"ref":"m3"},{"ref":"m1', "{results: [m3, m1", '{"n": 1', '{"a": "b", "pre']) expect(() => readJson(cut), cut).toThrow();
		for (const bad of ["", "abc", "{a b}", "[}", "[".repeat(100)]) expect(() => readJson(bad), bad).toThrow();
		expect(findJson("see {above} and [1] then {a:1}").map((f) => f.value)).toEqual([[1], { a: 1 }]);
	});
});
