import { env } from "cloudflare:workers";
import { SELF } from "cloudflare:test";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const models = env.AI as unknown as { set(answers: object): Promise<void>; asked(): Promise<{ model: string; input: any }[]> };
const URL = "https://lab.test";
const headers = (user = 1) => ({ authorization: `Bearer test-token-${user}` });
const api = (path: string, init: RequestInit = {}, user = 1) => SELF.fetch(`${URL}/api${path}`, { ...init, headers: { ...headers(user), ...init.headers } });
const KEY = "sk-test-key";

const saveKey = (key: string, service: string) => api(`/keys/${service}`, { method: "PUT", body: JSON.stringify({ key }) });

let answered: any[];
let refused = "";
/** The access that ChatGPT has ended before its time. */
let ended = "";
let logins = 0;
let renewable = true;
let joins = 0;
let talks = false;
let current = "";
beforeEach(() => {
	refused = ended = "";
	joins = logins = 0;
	renewable = true;
	answered = [];
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		const request = new Request(input as string, { method: init?.method, headers: init?.headers, body: init?.body });
		const allowed = request.headers.get("authorization") === `Bearer ${KEY}`;
		switch (request.url) {
			case "https://api.elevenlabs.io/v1/user":
				return Response.json({ detail: { status: request.headers.get("xi-api-key") === KEY ? "missing_permissions" : "invalid_api_key" } }, { status: 401 });
			case "https://api.elevenlabs.io/v1/single-use-token/realtime_scribe":
			case "https://api.elevenlabs.io/v1/single-use-token/ttd_websocket":
				return request.headers.get("xi-api-key") === KEY ? Response.json({ token: request.url.split("/").at(-1) }) : Response.json({ detail: { message: "No" } }, { status: 401 });
			case "https://api.deepseek.com/models":
				return new Response("{}", { status: allowed ? 200 : 401 });
			case "https://api.deepseek.com/chat/completions":
				answered.push(await request.json());
				return new Response(["Hel", "lo"].map((content) => `data: ${JSON.stringify({ choices: [{ delta: { content } }] })}\n\n`).join("") + "data: [DONE]\n\n");
			case "https://auth.openai.com/api/accounts/deviceauth/usercode":
				return Response.json({ device_auth_id: "d", user_code: "ABCD", interval: "5" });
			case "https://auth.openai.com/api/accounts/deviceauth/token":
				return Response.json({ authorization_code: "a", code_verifier: "v" });
			case "https://auth.openai.com/oauth/token": {
				const jwt = (claims: object) => `x.${btoa(JSON.stringify(claims))}.x`;
				if (request.headers.get("content-type") === "application/json" && !renewable) return new Response("{}", { status: 401 });
				return Response.json({ access_token: jwt({ exp: Date.now() / 1000 + 3600, n: ++logins }), refresh_token: "r", id_token: jwt({ "https://api.openai.com/auth": { chatgpt_account_id: "acc" } }) });
			}
			case "https://chatgpt.com/backend-api/codex/responses":
				answered.push({ account: request.headers.get("chatgpt-account-id"), ...(await request.json<object>()) });
				return new Response([{ type: "response.output_text.delta", delta: "Hi" }, { type: "response.completed" }].map((e) => `data: ${JSON.stringify(e)}\n\n`).join(""));
		}
		if (request.url.startsWith("https://chatgpt.com/backend-api/codex/realtime/calls?")) {
			if (ended && request.headers.get("authorization") === ended) return Response.json({ error: { message: "Expired", code: "token_expired" } }, { status: 401 });
			current = request.headers.get("authorization")!;
			answered.push(await request.json());
			return refused ? new Response(refused, { status: 429 }) : new Response("v=0 answer", { status: 201, headers: { location: "/v1/realtime/calls/rtc_1" } });
		}
		if (request.url === "https://api.openai.com/v1/live/rtc_1") {
			// It takes a moment to exist.
			if (!joins++) return new Response("not yet", { status: 404 });
			const { 0: client, 1: server } = new WebSocketPair();
			server.accept();
			server.addEventListener("message", (m) => {
				const said = JSON.parse(String(m.data));
				answered.push(said);
				if (said.type === "delegation.context.append") server.close(1000);
			});
			if (talks) server.send(JSON.stringify({ type: "output_transcript.added", item: { text: "It is far away" } }));
			else for (const e of [
				{ type: "input_transcript.added", item: { text: "How " } },
				{ type: "turn.done", turn: { role: "user", transcript: "How far?" } },
				{ type: "delegation.created", item: { id: "d1", target: "client", content: [{ type: "input_text", text: "The moon" }] } },
			]) server.send(JSON.stringify(e));
			return new Response(null, { status: 101, webSocket: client });
		}
		throw new Error(`Unexpected request to ${request.url}`);
	});
});
afterEach(() => vi.restoreAllMocks());

it("asks for a sign-in", async () => {
	expect((await SELF.fetch(URL, { redirect: "manual" })).headers.get("location")).toBe("/login");
	expect((await SELF.fetch(`${URL}/api/lab`)).status).toBe(401);
	expect((await api("/lab", {}, 5)).status).toBe(403);
	const page = await SELF.fetch(URL, { headers: headers() });
	expect(await page.text()).toContain("Start listening");
	expect(page.headers.get("content-security-policy")).toContain("connect-src 'self' wss://api.elevenlabs.io;");
	expect(page.headers.get("permissions-policy")).toContain("microphone=(self)");
});

it("keeps the user's keys, and never gives them out", async () => {
	for (const service of ["elevenlabs", "deepseek"]) {
		expect((await saveKey("x", service)).status).toBe(400);
		expect((await saveKey("sk-another-key", service)).status).toBe(400);
		expect((await saveKey(` ${KEY} `, service)).status).toBe(204);
		const lab = await (await api("/lab")).text();
		expect(JSON.parse(lab).keys).toEqual([service]);
		expect(lab).not.toContain(KEY);
		await api(`/keys/${service}`, { method: "DELETE" });
	}
	expect(JSON.parse(await (await api("/lab")).text()).keys).toEqual([]);
	expect((await saveKey(KEY, "nobody")).status).toBe(404);
});

it("lets the page listen and speak through ElevenLabs without knowing the key", async () => {
	expect((await api("/pass/live", { method: "POST" })).status).toBe(409);
	await saveKey(KEY, "elevenlabs");
	expect(await (await api("/pass/live", { method: "POST" })).json()).toEqual({ token: "realtime_scribe" });
	expect(await (await api("/pass/speak", { method: "POST" })).json()).toEqual({ token: "ttd_websocket" });
	expect((await api("/pass/clone", { method: "POST" })).status).toBe(404);
});

it("decides whether a sentence was for the assistant, from the conversation", async () => {
	const CLEF = "@cf/cloudflare/clef-2";
	await models.set({ [CLEF]: { answers: { for_it: { noul: 0.9 }, finished: { noul: 0.4 } } } });
	const gate = (asked: object) => api("/gate", { method: "POST", body: JSON.stringify({ name: "Juno", gate: CLEF, now: [{ who: "Your owner", text: "And tomorrow?" }], ...asked }) });
	const r = await gate({ before: [{ who: "Your owner", text: "Juno, will it rain?", ago: 4.2, forIt: true }, { who: "Speaker 2", text: "Hi", ago: 2 }] });
	expect(await r.json()).toEqual({ sure: 0.9, finished: 0.4, ms: expect.any(Number) });
	expect((await models.asked())[0].input.state).toMatchObject({ conversation_before: ["4 s ago, Your owner, to you: Juno, will it rain?", "2 s ago, Speaker 2: Hi"], just_said: ["Your owner: And tomorrow?"] });
	for (const wrong of [{ now: [] }, { name: "" }, { gate: "another" }]) expect((await gate(wrong)).status).toBe(400);
});

it("answers with DeepSeek or on the user's ChatGPT plan, piece by piece", async () => {
	const ask = (asked: object) => api("/answer", { method: "POST", body: JSON.stringify({ name: "Jarvis", model: "deepseek-flash", thinking: "none", timeZone: "Asia/Yerevan", turns: [{ role: "user", text: "Hi" }], ...asked }) });
	const said = async (r: Response) => (await r.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
	const FLASH = "@cf/deepseek-ai/deepseek-v4.1-flash-1214";
	await models.set({ [FLASH]: `data: ${JSON.stringify({ choices: [{ delta: { content: "Hey" } }] })}\n\ndata: [DONE]\n\n` });
	expect(await said(await ask({ model: FLASH }))).toEqual([{ text: "Hey" }, { ms: expect.any(Number) }]);
	expect((await models.asked())[0].input).toMatchObject({ stream: true, reasoning_effort: "none", messages: [{ role: "system" }, { role: "user", content: "Hi" }] });

	await said(await ask({ model: FLASH, silent: true }));
	expect(JSON.stringify((await models.asked()).at(-1)?.input)).toContain("still there");

	const luna = { model: "gpt-6-luna", thinking: "low" };
	expect((await ask({})).status).toBe(409);
	expect((await ask(luna)).status).toBe(409);

	expect((await saveKey("sk-another-key", "deepseek")).status).toBe(400);
	expect((await saveKey(KEY, "deepseek")).status).toBe(204);
	expect(await said(await ask({}))).toEqual([{ text: "Hel" }, { text: "lo" }, { ms: expect.any(Number) }]);
	expect(answered[0]).toMatchObject({ model: "deepseek-flash", stream: true, thinking: { type: "disabled" }, messages: [{ role: "system" }, { role: "user", content: "Hi" }] });

	expect(await (await api("/chatgpt/connect", { method: "POST" })).json()).toMatchObject({ userCode: "ABCD" });
	expect(await (await api("/chatgpt/poll", { method: "POST" })).json()).toEqual({ connected: true });
	expect(await said(await ask(luna))).toEqual([{ text: "Hi" }, { ms: expect.any(Number) }]);
	expect(answered[1]).toMatchObject({ account: "acc", model: "gpt-6-luna", service_tier: "priority", reasoning: { effort: "low" }, store: false });
	expect((await api("/chatgpt", { method: "DELETE" })).status).toBe(204);
	expect((await ask(luna)).status).toBe(409);

	for (const wrong of [{ turns: [] }, { turns: [{ role: "assistant", text: "Hi" }] }, { model: "another" }, { thinking: "max" }]) expect((await ask(wrong)).status).toBe(400);
});

it("calls GPT Live on the user's ChatGPT plan, and does what it hands over", async () => {
	const call = (sdp = "v=0 offer") => api("/gpt-live", { method: "POST", body: JSON.stringify({ name: "Jarvis", sdp, timeZone: "Europe/Berlin" }) });
	const said = async () => (await (await call()).text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
	expect((await call("nonsense")).status).toBe(400);
	expect((await call()).status).toBe(409);
	await api("/chatgpt/connect", { method: "POST" });
	await api("/chatgpt/poll", { method: "POST" });
	expect(await said()).toEqual([{ sdp: "v=0 answer" }, { role: "user", text: "How " }, { role: "user", whole: "How far?" }]);
	const [begun, helped, spoken] = answered;
	expect(begun).toMatchObject({ sdp: "v=0 offer", session: { model: "gpt-live-1.1-codex", delegation: { type: "client" } } });
	expect(begun.session.instructions).toContain("You are Jarvis");
	expect(helped.input.map((i: any) => i.content[0].text)).toEqual(["How far?", "The moon"]);
	expect(spoken).toMatchObject({ delegation_item_id: "d1", channel: "speakable", content: [{ text: "Hi" }] });

	const heard = (body: object) => api("/gpt-live/heard", { method: "POST", body: JSON.stringify(body) });
	expect((await heard({})).status).toBe(400);
	expect((await heard({ heard: "It is" })).status).toBe(204); // no call is running: nothing happens
	// While one is, GPT Live is told, and so is the model that helps it.
	talks = true;
	answered = [];
	const reader = (await call()).body!.getReader();
	const read = async (count: number) => {
		let text = "";
		while (text.split("\n").filter(Boolean).length < count) text += new TextDecoder().decode((await reader.read()).value);
		return text;
	};
	expect(await read(2)).toContain('"text":"It is far away"');
	expect((await heard({ heard: "It is" })).status).toBe(204);
	await vi.waitFor(() => expect(answered.at(-1)).toMatchObject({ type: "session.context.append", channel: "commentary" }));
	expect(answered.at(-1).content[0].text).toContain('heard only: "It is"');
	await reader.cancel();
	await vi.waitFor(() => expect(answered.at(-1)).toEqual({ type: "session.close" }));
	talks = false;

	// ChatGPT can end a login before its time: it is renewed.
	ended = current;
	expect((await said())[0]).toEqual({ sdp: "v=0 answer" });
	expect(current).not.toBe(ended);
	refused = JSON.stringify({ error: { type: "usage_limit_reached" } });
	expect(await said()).toEqual([{ failed: "Your ChatGPT plan's limit is used up for now" }]);
	refused = "";
	ended = current;
	renewable = false;
	expect(await said()).toEqual([{ failed: "The ChatGPT login ended. Connect it again." }]);
	expect((await (await api("/lab")).json<{ connected: boolean }>()).connected).toBe(false);
});

it("keeps recordings for a week, or until the user deletes them", async () => {
	const at = (kind: string, part: number) => `/recordings/3f0c5b0e-0000-4000-8000-000000000001/${kind}/${part}`;
	const put = (path: string, body: BodyInit = "x") => api(path, { method: "PUT", body });
	const count = () => env.DB.prepare("SELECT COUNT(*) AS n FROM recordings").first("n");
	await env.DB.prepare("INSERT INTO recordings VALUES ('old', 1, 'mic', 0, ?, x'00'), ('other', 2, 'mic', 0, ?, x'00')").bind(Date.now() - 8 * 86_400_000, Date.now()).run();
	expect((await put(at("mic", 0), new Uint8Array([1, 2]))).status).toBe(204);
	expect((await put(at("notes", 0), "{}\n")).status).toBe(204);
	expect(await count()).toBe(3);
	expect((await put(at("mic", 1440))).status).toBe(413);
	expect((await put(at("mic", 1), new Uint8Array(1_000_001))).status).toBe(413);
	expect((await put(at("video", 0))).status).toBe(404);
	expect((await SELF.fetch(`${URL}/api${at("mic", 0)}`, { method: "PUT", body: "x" })).status).toBe(401);
	expect((await api("/recordings", { method: "DELETE" })).status).toBe(204);
	expect(await count()).toBe(1);
});
