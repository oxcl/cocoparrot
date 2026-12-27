import { env } from "cloudflare:workers";
import { SELF } from "cloudflare:test";
import { afterEach, beforeEach, expect, it, vi } from "vitest";

const models = env.AI as unknown as { set(answers: object): Promise<void>; asked(): Promise<{ model: string; input: any }[]> };
const URL = "https://lab.test";
const headers = (user = 1) => ({ authorization: `Bearer test-token-${user}` });
const api = (path: string, init: RequestInit = {}, user = 1) => SELF.fetch(`${URL}/api${path}`, { ...init, headers: { ...headers(user), ...init.headers } });
const WHISPER = "@cf/openai/whisper-large-v3-turbo";
const NOVA = "@cf/deepgram/nova-3";
const SCRIBE = "elevenlabs/scribe-v3";
const KEY = "sk-or-test-key";

const form = (use: string[], { sound = "RIFF", language = "" } = {}) => {
	const body = new FormData();
	for (const m of use) body.append("model", m);
	body.append("language", language);
	if (sound) body.append("file", new File([sound], "audio.wav", { type: "audio/wav" }));
	return { method: "POST", body };
};
async function hear(use: string[], more = {}): Promise<any[]> {
	const r = await api("/hear", form(use, more));
	expect(r.status).toBe(200);
	return (await r.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
}
const saveKey = (key: string, service = "openrouter") => api(`/keys/${service}`, { method: "PUT", body: JSON.stringify({ key }) });

let elevenLabs: object[];
let answered: any[];
let openRouter: { listed: boolean; answer: [number, unknown]; asked: any[] };
beforeEach(() => {
	elevenLabs = [];
	answered = [];
	openRouter = { listed: true, answer: [200, { text: " Hallo. " }], asked: [] };
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		const request = new Request(input as string, { method: init?.method, headers: init?.headers, body: init?.body });
		const allowed = request.headers.get("authorization") === `Bearer ${KEY}`;
		switch (request.url) {
			case "https://openrouter.ai/api/v1/audio/transcriptions/models":
				return openRouter.listed ? Response.json({ data: [{ id: SCRIBE, name: "ElevenLabs: Scribe v3" }] }) : new Response("no", { status: 500 });
			case "https://api.elevenlabs.io/v1/user":
				return Response.json({ detail: { status: request.headers.get("xi-api-key") === KEY ? "missing_permissions" : "invalid_api_key" } }, { status: 401 });
			case "https://api.elevenlabs.io/v1/single-use-token/realtime_scribe":
				return request.headers.get("xi-api-key") === KEY ? Response.json({ token: "pass" }) : Response.json({ detail: { message: "No" } }, { status: 401 });
			case "https://api.elevenlabs.io/v1/speech-to-text": {
				const { file, ...fields } = Object.fromEntries(await request.formData()) as any;
				elevenLabs.push({ ...fields, file: await file.text() });
				return Response.json({ text: "Բարև", words: [{ type: "word", text: "Hi", speaker_id: "me" }, { type: "spacing", text: " ", speaker_id: "me" }, { type: "word", text: "you", speaker_id: "speaker_1" }] });
			}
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
				return Response.json({ access_token: jwt({ exp: Date.now() / 1000 + 3600 }), refresh_token: "r", id_token: jwt({ "https://api.openai.com/auth": { chatgpt_account_id: "acc" } }) });
			}
			case "https://chatgpt.com/backend-api/codex/responses":
				answered.push({ account: request.headers.get("chatgpt-account-id"), ...(await request.json<object>()) });
				return new Response([{ type: "response.output_text.delta", delta: "Hi" }, { type: "response.completed" }].map((e) => `data: ${JSON.stringify(e)}\n\n`).join(""));
			case "https://openrouter.ai/api/v1/key":
				return new Response("{}", { status: allowed ? 200 : 401 });
			case "https://openrouter.ai/api/v1/audio/transcriptions":
				openRouter.asked.push({ allowed, ...(await request.json<object>()) });
				return Response.json(openRouter.answer[1], { status: openRouter.answer[0] });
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

it("lists the models there are, without OpenRouter's if it doesn't answer", async () => {
	const ids = async () => ((await (await api("/lab")).json()) as any).models.map((m: any) => m.id);
	expect(await ids()).toEqual([WHISPER, NOVA, "scribe_v3", "scribe_v3+library", SCRIBE]);
	openRouter.listed = false;
	expect(await ids()).toEqual([WHISPER, NOVA, "scribe_v3", "scribe_v3+library"]);
});

it("gives a sentence to every model, and one that fails doesn't stop the others", async () => {
	await models.set({ [WHISPER]: { text: " Hello. " } });
	const all = await hear([WHISPER, NOVA, SCRIBE]);
	expect(all).toHaveLength(3);
	expect(all).toContainEqual({ model: WHISPER, text: "Hello.", ms: expect.any(Number) });
	expect(all).toContainEqual({ model: NOVA, failed: "no such model", ms: expect.any(Number) });
	expect(all).toContainEqual({ model: SCRIBE, failed: "It needs your key", ms: expect.any(Number) });
	expect(openRouter.asked).toEqual([]);
});

it("tells the models the language, if the user did", async () => {
	await models.set({ [WHISPER]: { text: "Hallo" }, [NOVA]: { results: { channels: [{ alternatives: [{ transcript: "Hallo" }] }] } } });
	await hear([WHISPER, NOVA], { language: "de" });
	expect((await models.asked()).map((a) => a.input)).toEqual([expect.objectContaining({ language: "de" }), expect.objectContaining({ language: "de" })]);
	await models.set({ [NOVA]: { results: {} } });
	expect(await hear([NOVA])).toMatchObject([{ text: "" }]);
	expect((await models.asked())[0].input).toMatchObject({ detect_language: true });
});

it("uses OpenRouter with the user's key, which never comes back", async () => {
	expect((await saveKey("x")).status).toBe(400);
	expect((await saveKey("sk-or-another-key")).status).toBe(400);
	expect((await saveKey(` ${KEY} `)).status).toBe(204);
	const lab = await (await api("/lab")).text();
	expect(JSON.parse(lab).keys).toEqual(["openrouter"]);
	expect(lab).not.toContain(KEY);

	expect(await hear([SCRIBE], { language: "hy" })).toMatchObject([{ model: SCRIBE, text: "Hallo." }]);
	expect(openRouter.asked).toEqual([{ allowed: true, model: SCRIBE, input_audio: { data: btoa("RIFF"), format: "wav" }, language: "hy" }]);
	openRouter.answer = [402, { error: { message: "Insufficient credits" } }];
	expect(await hear([SCRIBE])).toMatchObject([{ failed: "Insufficient credits" }]);

	await api("/keys/openrouter", { method: "DELETE" });
	expect(JSON.parse(await (await api("/lab")).text()).keys).toEqual([]);
	expect((await saveKey(KEY, "nobody")).status).toBe(404);
});

it("uses ElevenLabs with the user's key, also one that may do nothing else", async () => {
	expect((await saveKey("another-key", "elevenlabs")).status).toBe(400);
	expect((await api("/live", { method: "POST" })).status).toBe(409);
	expect((await saveKey(KEY, "elevenlabs")).status).toBe(204);
	expect(await (await api("/live", { method: "POST" })).json()).toEqual({ token: "pass" });
	expect(await hear(["scribe_v3"], { sound: `${"h".repeat(44)}sound`, language: "hy" })).toMatchObject([{ model: "scribe_v3", text: "Բարև" }]);
	expect(elevenLabs).toMatchObject([{ model_id: "scribe_v3", file: "sound", file_format: "pcm_s16le_16", language_code: "hy" }]);
	expect(await hear(["scribe_v3+library"])).toMatchObject([{ text: "[me] Hi [speaker_1] you" }]);
	expect(elevenLabs[1]).toMatchObject({ model_id: "scribe_v3", diarize: "true", use_speaker_library: "true" });
	await api("/keys/elevenlabs", { method: "DELETE" });
});

it("decides whether a sentence was for the assistant, from the conversation", async () => {
	const CLEF = "@cf/cloudflare/clef-2";
	await models.set({ [CLEF]: { answers: { for_it: { noul: 0.9 } } } });
	const gate = (asked: object) => api("/gate", { method: "POST", body: JSON.stringify({ name: "Juno", gate: CLEF, now: [{ who: "Your owner", text: "And tomorrow?" }], ...asked }) });
	const r = await gate({ before: [{ who: "Your owner", text: "Juno, will it rain?", ago: 4.2, forIt: true }, { who: "Speaker 2", text: "Hi", ago: 2 }] });
	expect(await r.json()).toEqual({ sure: 0.9, ms: expect.any(Number) });
	expect((await models.asked())[0].input.state).toMatchObject({ conversation_before: ["4 s ago, Your owner, to you: Juno, will it rain?", "2 s ago, Speaker 2: Hi"], just_said: ["Your owner: And tomorrow?"] });
	for (const wrong of [{ now: [] }, { name: "" }, { gate: "another" }]) expect((await gate(wrong)).status).toBe(400);
});

it("takes only a recording, a model there is and a language", async () => {
	const status = async (use: string[], more = {}) => (await api("/hear", form(use, more))).status;
	expect(await status([WHISPER], { sound: "" })).toBe(400);
	expect(await status(["nothing"])).toBe(400);
	expect(await status([WHISPER], { language: "German" })).toBe(400);
	expect(await status([WHISPER], { sound: "x".repeat(1_960_000) })).toBe(413);
	expect((await api("/hear", { method: "POST", body: "{}" })).status).toBe(400);
});

it("answers with DeepSeek or on the user's ChatGPT plan, piece by piece", async () => {
	const ask = (asked: object) => api("/answer", { method: "POST", body: JSON.stringify({ name: "Jarvis", model: "deepseek-flash", thinking: "none", timeZone: "Asia/Yerevan", turns: [{ role: "user", text: "Hi" }], ...asked }) });
	const said = async (r: Response) => (await r.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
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
