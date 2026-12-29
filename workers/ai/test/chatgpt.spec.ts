import { env } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { StepRequest } from "@coco/ai-sdk";
import { liveLogin } from "../src/live";
import { step } from "../src/step";
import { transcribe, type VoiceEnv } from "../src/transcribe";
import { read, search } from "../src/web";

const jwt = (name: string, endsIn: number) => `x.${btoa(JSON.stringify({ name, exp: Math.floor(Date.now() / 1000) + endsIn }))}.x`;
const HOUR = 3600;

/** OpenAI: one valid token at a time; what renews a login works once. */
let valid: string;
let refresh: string;
let ended: boolean;
let renewals: number;
let calls: { url: string; headers: Headers; body: any }[];
let answer: () => Response;

const sse = (...events: object[]) => new Response(events.map((e) => `event: x\ndata: ${JSON.stringify(e)}\n\n`).join(""));

beforeEach(() => {
	[valid, refresh, ended, renewals, calls] = [jwt("first", HOUR), "r0", false, 0, []];
	vi.spyOn(console, "error").mockImplementation(() => {});
	vi.stubGlobal("fetch", async (url: string, init: RequestInit) => {
		if (url === "https://auth.openai.com/oauth/token") {
			if (ended || JSON.parse(init.body as string).refresh_token !== refresh) return Response.json({ error: "invalid_grant" }, { status: 400 });
			valid = jwt(`renewed${++renewals}`, HOUR);
			refresh = `r${renewals}`;
			return Response.json({ access_token: valid, refresh_token: refresh });
		}
		const headers = new Headers(init.headers);
		calls.push({ url, headers, body: init.body instanceof FormData ? init.body : JSON.parse(init.body as string) });
		return headers.get("authorization") === `Bearer ${valid}` ? answer() : Response.json({ detail: "Unauthorized" }, { status: 401 });
	});
});
afterEach(() => {
	vi.unstubAllGlobals();
	vi.restoreAllMocks();
});

/** Every sign-in is another secret. */
let signIns = 0;
const signedIn = (access = valid): VoiceEnv => ({ CHATGPT: env.CHATGPT, AI_URL: "chatgpt", CHATGPT_LOGIN: JSON.stringify({ access, refresh, accountId: "acc", at: ++signIns }) });
const req: StepRequest = {
	userId: 1,
	feature: "search",
	messages: [
		{ role: "system", content: "Be short." },
		{ role: "user", content: "Where is it?" },
		{ role: "assistant", content: "", toolCalls: [{ id: "c1", name: "search", arguments: "{\"q\":\"it\"}" }] },
		{ role: "tool", toolCallId: "c1", content: "nothing" },
	],
	tools: [{ name: "finish", description: "Ends it", parameters: { type: "object", properties: {} } }],
	toolChoice: { name: "finish" },
	maxTokens: 500,
};
const finished = () =>
	sse(
		{ type: "response.created" },
		{ type: "response.output_item.done", item: { type: "reasoning" } },
		{ type: "response.output_item.done", item: { type: "message", content: [{ type: "output_text", text: "Not found." }] } },
		{ type: "response.output_item.done", item: { type: "function_call", call_id: "c2", name: "finish", arguments: "{}" } },
		{ type: "response.completed", response: { usage: { total_tokens: 12 } } },
	);

describe("ChatGPT plan", () => {
	it("a turn with tools goes the way Codex asks", async () => {
		answer = finished;
		expect(await step(signedIn(), req)).toEqual({ text: "Not found.", toolCalls: [{ id: "c2", name: "finish", arguments: "{}" }], tokens: 12 });
		const [{ url, headers, body }] = calls;
		expect(url).toBe("https://chatgpt.com/backend-api/codex/responses");
		expect(headers.get("chatgpt-account-id")).toBe("acc");
		expect(body).toMatchObject({
			stream: true,
			store: false,
			instructions: "Be short.",
			input: [
				{ role: "user", content: [{ type: "input_text", text: "Where is it?" }] },
				{ type: "function_call", call_id: "c1", name: "search" },
				{ type: "function_call_output", call_id: "c1", output: "nothing" },
			],
			tools: [{ type: "function", name: "finish" }],
			tool_choice: { type: "function", name: "finish" },
		});
		expect(Object.keys(body)).not.toContain("max_output_tokens");
	});

	it("an old login is renewed once for all who ask, and the renewed one is kept", async () => {
		answer = finished;
		const login = signedIn(jwt("old", 60));
		const all = await Promise.all([step(login, req), step(login, req), step(login, req)]);
		expect(all.every((r) => !("error" in r))).toBe(true);
		expect(renewals).toBe(1);
		await step(login, req);
		expect(renewals).toBe(1);
	});

	it("one that isn't taken any more is renewed, and a new sign-in replaces one that ended", async () => {
		answer = finished;
		const login = signedIn(jwt("taken back", HOUR));
		expect(await step(login, req)).toMatchObject({ text: "Not found." });
		ended = true;
		valid = "nothing";
		expect(await step(login, req)).toEqual({ error: "ai_unavailable", status: 502, message: "ChatGPT ended the sign-in. Sign in again in Coco Cloud, under AI." });
		// It isn't asked again and again.
		const before = calls.length;
		await step(login, req);
		expect(calls.length).toBe(before);
		[ended, valid, refresh] = [false, jwt("again", HOUR), "r9"];
		expect(await step(signedIn(), req)).toMatchObject({ text: "Not found." });
	});

	it("a phone that talks gets what is good for now, renewed when it wasn't taken, and never what renews it", async () => {
		const login = signedIn();
		const first = await liveLogin(login);
		expect(first).toEqual({ access: valid, account: "acc", until: expect.any(Number) });
		const second = await liveLogin(login, valid);
		expect(renewals).toBe(1);
		expect(second).toMatchObject({ access: valid });
		expect(second).not.toEqual(first);
		ended = true;
		expect(await liveLogin(login, valid)).toMatchObject({ error: "ai_off", message: expect.stringContaining("Sign in again") });
		expect(await liveLogin({ ...signedIn(), LIVE_URL: "off" })).toMatchObject({ error: "ai_off" });
	});

	it("says when the plan is used up, and an answer that is cut off is none", async () => {
		answer = () => Response.json({ error: { type: "usage_limit_reached", resets_at: 1_900_000_000 } }, { status: 429 });
		expect(await step(signedIn(), req)).toEqual({ error: "ai_used_up", status: 429, message: "What your AI plan allows is used up for now", retryAt: 1_900_000_000_000 });
		answer = () => sse({ type: "response.output_text.delta", delta: "Not" });
		expect(await step(signedIn(), req)).toMatchObject({ error: "ai_unavailable" });
	});

	it("work goes to Sol, and to Luna in a plan without it", async () => {
		answer = finished;
		await step(signedIn(), { ...req, feature: "work" });
		expect(calls.at(-1)!.body).toMatchObject({ model: "gpt-6.2-sol", reasoning: { effort: "medium" } });
		answer = () => (calls.at(-1)!.body.model === "gpt-6.2-sol" ? Response.json({ detail: "not supported" }, { status: 400 }) : finished());
		expect(await step(signedIn(), { ...req, feature: "work" })).toMatchObject({ text: "Not found." });
		expect(calls.at(-1)!.body.model).toBe("gpt-6-luna");
	});

	const browsed = (action: object | null, said: object) =>
		sse(
			...(action ? [{ type: "response.output_item.done", item: { type: "web_search_call", action } }] : []),
			{ type: "response.output_item.done", item: { type: "message", content: [{ type: "output_text", text: JSON.stringify(said) }] } },
			{ type: "response.completed", response: {} },
		);

	it("searches, and an answer without a search is none", async () => {
		const results = [{ title: "A", url: "https://a.example/x?utm_source=openai", text: "About it", publishedAt: null }, { title: "B", url: "http://10.0.0.1/", text: "", publishedAt: null }];
		answer = () => browsed({ type: "search" }, { results });
		expect(await search(signedIn(), { userId: 1, query: "it" })).toEqual({ results: [{ title: "A", url: "https://a.example/x", text: "About it" }] });
		expect(calls.at(-1)!.body).toMatchObject({ model: "gpt-6-luna", tools: [{ type: "web_search" }], text: { format: { type: "json_schema" } } });
		answer = () => browsed(null, { results });
		expect(await search(signedIn(), { userId: 1, query: "it" })).toMatchObject({ error: "ai_unavailable" });
	});

	it("reads a page only when it really opened it", async () => {
		const openai = globalThis.fetch;
		vi.stubGlobal("fetch", async (url: string, init: RequestInit) => (url.startsWith("https://jobs.example/") ? new Response("no robots", { status: 403 }) : openai(url, init)));
		const said = { opened: true, title: "Job", text: "Do things" };
		const page = { userId: 1, url: "https://jobs.example/1" };
		answer = () => browsed({ type: "open_page", url: "https://jobs.example/1" }, said);
		expect(await read(signedIn(), page)).toEqual({ url: page.url, title: "Job", text: "Do things", truncated: false });
		answer = () => browsed({ type: "search" }, said);
		expect(await read(signedIn(), page)).toMatchObject({ error: "page_unreadable" });
	});

	it("writes down speech, a recording a second time when the login had to be renewed", async () => {
		answer = () => Response.json({ text: " Hello. " });
		expect(await transcribe(signedIn(jwt("taken back", HOUR)), { userId: 1, audio: new Uint8Array([1, 2]), type: "audio/webm;codecs=opus", language: "fa" })).toEqual({ text: "Hello." });
		const { url, body } = calls.at(-1)!;
		expect(url).toBe("https://chatgpt.com/backend-api/transcribe");
		expect([body.get("file").name, body.get("file").size, body.get("language")]).toEqual(["voice.webm", 2, "fa"]);
	});
});
