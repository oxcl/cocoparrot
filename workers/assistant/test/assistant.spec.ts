import { env, runDurableObjectAlarm, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { afterEach, describe, expect, it, vi } from "vitest";
import { spoken } from "../src/simple";
import { sessionFor } from "../src/voice";
import { quickAction } from "../src/phone";
import { split } from "../src/assistant";
import { calls, delegation, fakeOpenAI, says } from "./openai";

const BASE = "https://assistant.test/api/v1";
const [OWNER, ALICE, MALLORY] = [1, 2, 5];
const signIn = (user: number) => fakeSessionToken(user, crypto.randomUUID());
let openai: ReturnType<typeof fakeOpenAI>;
let token = "";

const api = async (path: string, method = "GET", as = token) => {
	const r = await SELF.fetch(BASE + path, { method, headers: { authorization: `Bearer ${as}`, "content-type": "application/json" } });
	return { status: r.status, data: await r.json<any>() };
};

async function connect(as = token) {
	openai.state.approved = true;
	await api("/chatgpt/connect", "POST", as);
	expect((await api("/chatgpt/poll", "POST", as)).data).toEqual({ connected: true });
}

/** Opens a call like the phone does; `got` collects what it is told. */
async function dial(choices: object = {}) {
	const r = await SELF.fetch(`${BASE}/call`, {
		method: "POST",
		headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
		body: JSON.stringify({ conversation: crypto.randomUUID(), sdp: "v=0 offer", timeZone: "Asia/Yerevan", ...choices }),
	});
	expect(r.status).toBe(200);
	const reader = r.body!.pipeThrough(new TextDecoderStream()).getReader();
	const got: any[] = [];
	let closed = false;
	void (async () => {
		for (let text = ""; ; ) {
			const { value, done } = await reader.read();
			if (done) break;
			text += value;
			const lines = text.split("\n");
			text = lines.pop()!;
			for (const line of lines) if (line) got.push(JSON.parse(line));
		}
		closed = true;
	})().catch(() => void (closed = true));
	const joined = () => vi.waitFor(() => expect(openai.state.control).toBeDefined(), 5000);
	return { joined, hangUp: () => reader.cancel(), got, isClosed: () => closed, answered: () => vi.waitFor(() => expect(got[0]?.type).toBe("answer"), 5000) };
}

const PHONE = ["flashlight", "camera", "open_app", "close", "set_timer", "set_volume", "see_screen", "tap", "type_text", "scroll", "press_key"].map((n) => `phone__${n}`);
const MEMORY = ["memory__find_conversations", "memory__read_conversation"];
/** The phone reports on what it was told to do. */
const report = (id: string, ok: boolean, text: string, picture?: string) => SELF.fetch(`${BASE}/done`, { method: "POST", headers: { authorization: `Bearer ${token}`, "content-type": "application/json" }, body: JSON.stringify({ id, ok, text, picture }) });

/** What the pretend app was asked since the last time. */
const usedApps = async () => (await (env.BIRTHDAY as unknown as Fetcher).fetch("https://birthday/")).json<any[]>();

function start() {
	openai = fakeOpenAI();
	token = signIn(OWNER);
}
afterEach(async () => {
	await api("/chatgpt", "DELETE");
	await openai.restore();
});

describe("access and the ChatGPT login", () => {
	it("needs a user who may use the app", async () => {
		start();
		expect((await SELF.fetch(`${BASE}/chatgpt`)).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/call`, { method: "POST", body: "{}" })).status).toBe(401);
		expect((await api("/call", "POST", signIn(MALLORY))).status).toBe(403);
		expect((await api("/chatgpt", "GET", signIn(MALLORY))).status).toBe(403);
		expect((await api("/call", "POST")).status).toBe(400);
	});

	it("connects once the code is approved, for that user only", async () => {
		start();
		expect((await api("/chatgpt/connect", "POST")).data).toEqual({ userCode: "ABCD-EFGHI", url: "https://auth.openai.com/codex/device", intervalSec: 5 });
		expect((await api("/chatgpt/poll", "POST")).data).toEqual({ connected: false });
		openai.state.approved = true;
		expect((await api("/chatgpt/poll", "POST")).data).toEqual({ connected: true });
		expect((await api("/chatgpt")).data).toEqual({ connected: true });
		expect((await api("/chatgpt", "GET", signIn(ALICE))).data).toEqual({ connected: false });
		expect((await api("/chatgpt", "DELETE")).data).toEqual({ connected: false });
		expect((await api("/chatgpt")).data).toEqual({ connected: false });
	});

	it("renews an old login, and forgets one that was ended", async () => {
		start();
		openai.state.expiresInSec = 10;
		await connect();
		await (await dial()).joined();
		expect(openai.seen.refreshes).toBe(1);

		await connect();
		openai.state.refreshStatus = 400;
		const call = await dial();
		await vi.waitFor(() => expect(call.got[0]).toMatchObject({ type: "error", reason: "login" }));
		expect((await api("/chatgpt")).data).toEqual({ connected: false });
	});
});

describe("a call", () => {
	it("passes the offer on, answers before the control socket is there, and tells what is said", async () => {
		start();
		await connect();
		const call = await dial({ voice: "cove", prompt: "Be Fred" });
		await call.answered();
		expect(call.got[0].sdp).toBe("v=0 answer");
		expect(openai.state.control).toBeUndefined();
		const { headers, body } = openai.seen.calls[0]!;
		expect(headers.get("chatgpt-account-id")).toBe("acct");
		expect(body).toMatchObject({ sdp: "v=0 offer", session: { model: "gpt-live-1.1-codex", audio: { output: { voice: "cove" } }, delegation: { type: "client" } } });
		expect(body.session.instructions).toContain("Be Fred");
		expect(body.session.instructions).toContain("(Asia/Yerevan)");

		await call.joined();
		await openai.emit({ type: "input_transcript.added", item: { text: "Hel" } });
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Hello" } });
		await openai.emit({ type: "output_transcript.added", item: { text: "Hi" } });
		await vi.waitFor(() => expect(call.got).toHaveLength(4));
		expect(call.got.slice(1)).toEqual([
			{ type: "speaking", role: "user", text: "Hel" },
			{ type: "said", role: "user", text: "Hello" },
			{ type: "speaking", role: "assistant", text: "Hi" },
		]);

		await call.hangUp();
		await vi.waitFor(() => expect(openai.seen.control.at(-1)).toEqual({ type: "session.close" }));
	});

	it("hands work to the text model, which uses the user's apps", async () => {
		start();
		await connect();
		openai.state.answers = [[calls("birthday__list_people", { days: 7 })], [says("Sara is next.")]];
		await usedApps();
		const call = await dial({ locked: false, userId: 7 });
		await call.joined();
		expect(openai.seen.calls[0]!.body.session.instructions).toContain("(Coco Birthday, Coco Calendar)");
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Any birthdays?" } });
		await openai.emit(delegation("d1", "next birthday"));
		await vi.waitFor(() => expect(openai.seen.control).toEqual([{ type: "delegation.context.append", delegation_item_id: "d1", channel: "speakable", content: [{ type: "input_text", text: "Sara is next." }] }]));
		const [first, second] = openai.seen.asked;
		expect(first.model).toBe("gpt-6.2-sol");
		expect(first.instructions).toContain("Keeps birthdays.");
		expect(first.instructions).toContain("goes into Coco Calendar");
		// What changes or deletes something, or doesn't say, is offered only of the calendar.
		expect(first.tools.map((t: any) => t.name)).toEqual([...PHONE, ...MEMORY, "birthday__list_people", "birthday__add_person", "calendar__delete_event"]);
		expect(JSON.parse(first.input[0].content[0].text)).toEqual({ request: "next birthday", conversation: "user: Any birthdays?" });
		expect(second.input.at(-1)).toEqual({ type: "function_call_output", call_id: "c1", output: "Sara, in 3 days" });
		expect((await usedApps()).at(-1)).toEqual({ userId: OWNER, method: "tools/call", name: "list_people", arguments: { days: 7 } });
	});

	it("changes and deletes in the calendar", async () => {
		start();
		await connect();
		openai.state.answers = [[calls("calendar__delete_event", { id: "e1" })], [says("It's gone.")]];
		const call = await dial({ locked: false });
		await call.joined();
		await openai.emit(delegation("d1", "delete the meeting"));
		await vi.waitFor(() => expect(openai.seen.asked).toHaveLength(2));
		expect(openai.seen.asked[1].input.at(-1).output).toBe('delete_event {"id":"e1"}');
	});

	it("has a locked phone unlocked before it uses the apps, also one that doesn't say", async () => {
		start();
		await connect();
		await usedApps();
		for (const choices of [{ locked: true }, {}]) {
			openai.state.control = undefined;
			openai.seen.joins = 0;
			openai.state.answers = [[calls("birthday__list_people", {})], [says("You have to unlock it.")], [calls("birthday__list_people", {}), calls("memory__find_conversations", {}, "c2")], [calls("birthday__list_people", {})], [says("Sara.")]];
			const call = await dial(choices);
			await call.joined();
			const told = () => call.got.filter((g) => g.type === "do");
			const asked = () => openai.seen.asked.slice(before);
			const before = openai.seen.asked.length;
			expect(openai.seen.calls.at(-1)!.body.session.instructions).toContain("The phone is locked");
			expect(openai.seen.calls.at(-1)!.body.session.instructions).not.toContain("latest conversations");
			await openai.emit(delegation("d1", "next birthday"));
			await vi.waitFor(() => expect(told()).toHaveLength(1));
			expect(told()[0].action).toEqual({ type: "unlock" });
			expect(await usedApps()).not.toContainEqual(expect.objectContaining({ method: "tools/call" }));
			await report(told()[0].id, false, "The phone is still locked");
			await vi.waitFor(() => expect(asked()).toHaveLength(2));
			expect(asked()[0].instructions).toContain("Your memory");
			expect(asked()[0].instructions).not.toMatch(/latest conversations|haven't talked/);
			expect(asked()[1].input.at(-1).output).toBe("Failed: The phone is still locked");

			await openai.emit(delegation("d2", "now"));
			await vi.waitFor(() => expect(told()).toHaveLength(2));
			await report(told()[1].id, true, "The phone is unlocked");
			await vi.waitFor(() => expect(asked()).toHaveLength(5));
			expect(asked()[3].input.at(-2).output).toBe("Sara, in 3 days");
			expect(told()).toHaveLength(2); // asked once, for all of them and from then on
			await usedApps();
			await call.hangUp();
		}
	});

	it("sees the screen and uses it, step by step, and keeps only the newest picture", async () => {
		start();
		await connect();
		openai.state.answers = [
			[calls("phone__see_screen", { picture: true })],
			[calls("phone__tap", { element: 4, confirm: "" })],
			[calls("phone__type_text", { element: 9, text: "Hi", enter: false, confirm: "" }), calls("phone__tap", { confirm: "" }, "c2")],
			[calls("phone__tap", { x: 700, y: 1500, confirm: "Send 'Hi' to Sara" })],
			[says("You refused.")],
		];
		const conversation = crypto.randomUUID();
		const call = await dial({ conversation, locked: false });
		await call.joined();
		const told = () => call.got.filter((g) => g.type === "do");
		const outputs = (n: number) => openai.seen.asked[n].input.filter((i: any) => i.type === "function_call_output").map((i: any) => i.output);
		await openai.emit(delegation("d1", "write hi to Sara"));
		const steps: [object, boolean, string, string?][] = [
			[{ type: "see", picture: true }, true, "Telegram", "AAAA"],
			[{ type: "tap", element: 4, long: false, confirm: "" }, true, "Sara", "BBBB"],
			[{ type: "type", element: 9, text: "Hi", enter: false, confirm: "" }, true, "x".repeat(30_000)],
			[{ type: "tap", x: 700, y: 1500, long: false, confirm: "Send 'Hi' to Sara" }, false, "The user said no"],
		];
		for (const [n, [action, ok, text, picture]] of steps.entries()) {
			await vi.waitFor(() => expect(told()).toHaveLength(n + 1));
			expect(told()[n].action).toEqual(action);
			expect(told()[n]).not.toHaveProperty("learn");
			expect((await report(told()[n].id, ok, text, picture)).status).toBe(204);
		}
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(1));
		const picture = (data: string) => ({ type: "input_image", image_url: `data:image/jpeg;base64,${data}` });
		expect(outputs(1)).toEqual([[{ type: "input_text", text: "Telegram" }, picture("AAAA")]]);
		expect(outputs(2)).toEqual(["Telegram\n(an earlier picture)", [{ type: "input_text", text: "Sara" }, picture("BBBB")]]);
		expect(outputs(3).slice(2)).toEqual(["x".repeat(20_000), "Failed: Give an element, or x and y"]);
		expect(outputs(4).at(-1)).toBe("Failed: The user said no");
		expect((await report("x", true, "", "not base64!")).status).toBe(400);

		// All of it can be looked at afterwards, with the screen after each step.
		const jpeg = new Uint8Array([0xff, 0xd8, 0xff, 1]);
		const put = (id: string, body: BodyInit) => SELF.fetch(`${BASE}/steps/${id}/picture`, { method: "PUT", headers: { authorization: `Bearer ${token}` }, body });
		expect((await put(told()[2].id, jpeg)).status).toBe(204);
		expect((await put(told()[2].id, "<script>")).status).toBe(400);
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Write <hi> to Sara" } });
		await vi.waitFor(async () => expect((await api(`/conversations/${conversation}`)).data.messages).toHaveLength(1));
		const { steps: kept } = (await api(`/conversations/${conversation}`)).data;
		expect(kept.map((s: any) => [s.name, s.ok, s.picture])).toEqual([["request", true, false], ["phone__see", true, true], ["phone__tap", true, true], ["phone__type", true, true], ["phone__tap", false, false]]);
		expect(kept[0]).toMatchObject({ input: JSON.stringify({ request: "write hi to Sara" }), output: "You refused.", ms: expect.any(Number) });
		const get = (path: string, as = token) => SELF.fetch(BASE + path, { headers: { authorization: `Bearer ${as}` } });
		expect(new Uint8Array(await (await get(`/steps/${told()[2].id}/picture`)).arrayBuffer())).toEqual(jpeg);
		expect((await get(`/steps/${told()[2].id}/picture`, signIn(ALICE))).status).toBe(404);
		const page = await (await get(`/conversations/${conversation}/report`)).text();
		expect(page).toContain("Write &#60;hi&#62; to Sara");
		expect(page).toContain(`data:image/jpeg;base64,${btoa(String.fromCharCode(...jpeg))}`);
		await SELF.fetch(`${BASE}/conversations/${conversation}`, { method: "DELETE", headers: { authorization: `Bearer ${token}` } });
		expect((await get(`/steps/${told()[2].id}/picture`)).status).toBe(404);
	});

	it("goes on without an app that refuses, and says when the text model fails", async () => {
		start();
		token = signIn(ALICE);
		await connect();
		openai.state.answers = [[says("I can't look.")]];
		const call = await dial({ locked: false });
		await call.joined();
		await openai.emit(delegation("d1", "next birthday"), String(ALICE));
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(1));
		expect(openai.seen.asked[0].instructions).toContain("This user doesn't have Coco Birthday");
		expect(openai.seen.asked[0].tools.map((t: any) => t.name)).toEqual([...PHONE, ...MEMORY]);
		await openai.emit(delegation("d2", "again"), String(ALICE)); // no answer is prepared: the request breaks
		await vi.waitFor(() => expect(openai.seen.control[1]).toMatchObject({ delegation_item_id: "d2", channel: "speakable", content: [{ text: expect.stringContaining("technical problem") }] }));
	});

	it("does a plain command while it is still being said, once, and without the text model", async () => {
		start();
		await connect();
		const call = await dial({ locked: true });
		await call.joined();
		const told = () => call.got.filter((g) => g.type === "do");
		await openai.emit({ type: "input_transcript.added", item: { text: "Turn on the" } });
		await openai.emit({ type: "input_transcript.added", item: { text: " flashlight" } });
		await vi.waitFor(() => expect(told()).toHaveLength(1));
		expect(told()[0].action).toEqual({ type: "flashlight", on: true });
		expect((await report(told()[0].id, true, "The flashlight is on")).status).toBe(204);
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Turn on the flashlight." } });
		await openai.emit(delegation("d1", "Turn on the flashlight"));
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(1));
		expect(openai.seen.control[0]).toMatchObject({ delegation_item_id: "d1", channel: "commentary", content: [{ text: "Done, and the user sees it: The flashlight is on. Say nothing." }] });
		// What the voice says to it isn't heard, until the user speaks again.
		await openai.emit({ type: "output_transcript.added", item: { text: "Got it" } });
		await openai.emit({ type: "turn.done", turn: { role: "assistant", transcript: "Got it" } });
		await openai.emit({ type: "input_transcript.added", item: { text: "Turn off the flashlight" } });
		await vi.waitFor(() => expect(told()).toHaveLength(2));
		// This one goes on, and so does the voice.
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Turn off the flashlight and tell me a joke" } });
		await openai.emit({ type: "output_transcript.added", item: { text: "Knock" } });
		await vi.waitFor(() => expect(call.got.at(-1)).toEqual({ type: "speaking", role: "assistant", text: "Knock" }));
		expect(call.got.filter((g) => g.type === "mood").map((g) => g.quiet)).toEqual([true, false, true, false]);
		expect(JSON.stringify(call.got)).not.toContain("Got it");
		expect(openai.seen.asked).toEqual([]);
	});

	it("leaves to the text model what the phone can't do at once, and what isn't a plain command", async () => {
		start();
		await connect();
		openai.state.answers = [[calls("phone__open_app", { name: "Instagram", always: true })], [says("There is no Instagram.")], [calls("phone__set_timer", { seconds: 0 })], [says("How long?")]];
		const call = await dial();
		await call.joined();
		const told = () => call.got.filter((g) => g.type === "do");
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Open Insta" } });
		await openai.emit(delegation("d1", "open insta"));
		for (const [n, action] of [{ type: "open_app", name: "insta", exact: true }, { type: "open_app", name: "Instagram", exact: false }].entries()) {
			await vi.waitFor(() => expect(told()).toHaveLength(n + 1));
			expect(told()[n].action).toEqual(action);
			expect(told()[n].learn).toBe(n ? "open insta" : undefined);
			await report(told()[n].id, false, "There is no such app");
		}
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(1));
		expect(openai.seen.asked[1].input.at(-1).output).toBe("Failed: There is no such app");
		await openai.emit(delegation("d2", "set a timer"));
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(2));
		expect(openai.seen.asked[3].input.at(-1).output).toContain("from 1 to 86400");
		expect(told()).toHaveLength(2);
	});

	it("lets a newer request stop the running one, and remembers both", async () => {
		start();
		await connect();
		let finish!: (items: object[]) => void;
		openai.state.answers = [new Promise<object[]>((r) => (finish = r)), [says("Both done.")]];
		const call = await dial({ locked: false });
		await call.joined();
		await openai.emit(delegation("d1", "one"));
		await vi.waitFor(() => expect(openai.seen.asked).toHaveLength(1));
		await openai.emit(delegation("d2", "two"));
		finish([says("One.")]);
		await vi.waitFor(() => expect(openai.seen.control).toHaveLength(1));
		expect(openai.seen.control[0]).toMatchObject({ delegation_item_id: "d2", content: [{ text: "Both done." }] });
		expect(call.got.filter((g) => g.type === "mood")).toEqual([{ type: "mood", quiet: true, working: true }, { type: "mood", quiet: false, working: true }, { type: "mood", quiet: false, working: false }]);
		expect(openai.seen.asked[1].input.map((i: any) => JSON.parse(i.content[0].text).request)).toEqual(["one", "two"]);
	});

	it("closes OpenAI's side when the phone leaves before it is joined", async () => {
		start();
		await connect();
		const call = await dial();
		await call.answered();
		await call.hangUp();
		await vi.waitFor(() => expect(openai.seen.control).toEqual([{ type: "session.close" }]));
	});

	it("says why it can't start, and hangs up", async () => {
		start();
		const early = await dial();
		await vi.waitFor(() => expect(early.got[0]).toMatchObject({ type: "error", reason: "login" }));
		await connect();
		openai.state.callStatus = 500;
		openai.state.refusal = "<html>secret details</html>";
		const broken = await dial();
		await vi.waitFor(() => expect(broken.got).toEqual([{ type: "error", reason: "failed" }]));
		openai.state.callStatus = 429;
		openai.state.refusal = JSON.stringify({ error: { type: "usage_limit_reached", message: "The usage limit has been reached", resets_at: 1798113954 } });
		const call = await dial();
		await vi.waitFor(() => expect(call.got).toEqual([{ type: "error", reason: "limit", until: 1798113954000 }]));
		await vi.waitFor(() => expect(call.isClosed()).toBe(true));
	});

	it("ends the running call when a new one starts", async () => {
		start();
		await connect();
		const first = await dial();
		await first.answered();
		const second = await dial();
		await second.answered();
		await vi.waitFor(() => expect(first.isClosed()).toBe(true));
		expect(second.isClosed()).toBe(false);
	});
});

describe("the simple voice", () => {
	const ai = (path: string, body?: unknown) => (env.AI as unknown as Fetcher).fetch(`https://ai${path}`, body === undefined ? {} : { method: "POST", body: JSON.stringify(body) });
	async function ask(request: object = {}, file: Blob | null = new Blob(["RIFF"])) {
		const body = new FormData();
		if (file) body.append("file", file, "audio.wav");
		body.append("request", JSON.stringify({ conversation: crypto.randomUUID(), ...request }));
		const r = await SELF.fetch(`${BASE}/ask`, { method: "POST", headers: { authorization: `Bearer ${token}` }, body });
		return r.ok ? (await r.text()).trim().split("\n").map((l) => JSON.parse(l)) : r.status;
	}
	afterEach(async () => void (await ai("/reset", {})));

	it("writes down a recording and answers it, also when calls are refused", async () => {
		start();
		await connect();
		openai.state.callStatus = 429;
		await ai("/script", [{ text: "[en] Hello" }, { text: "[en] It is **noon**." }]);
		const conversation = crypto.randomUUID();
		await ask({ conversation, text: "Hi" }, null);
		await ai("/steps");
		expect(await ask({ conversation, prompt: "Be Fred", timeZone: "Asia/Yerevan" })).toEqual([
			{ type: "said", role: "user", text: "What time is it?" },
			{ type: "said", role: "assistant", text: "It is noon.", language: "en" },
		]);
		expect(openai.seen.recordings).toEqual([4]);
		const step = (await (await ai("/steps")).json<any[]>()).at(-1);
		expect(step).toMatchObject({ userId: OWNER, feature: "assistant", tools: [] });
		expect(step.messages.map((m: any) => m.role)).toEqual(["system", "user", "assistant", "user"]);
		expect(step.messages[0].content).toContain("Be Fred");
	});

	it("gives the phone its speech models, and nothing else", async () => {
		start();
		await env.SPEECH.put("en-1.zip", "model");
		const get = (file: string, as = token) => SELF.fetch(`${BASE}/speech/${file}`, { headers: { authorization: `Bearer ${as}` } });
		expect(await (await get("en-1.zip")).text()).toBe("model");
		for (const file of ["fa-1.zip", "secret.txt"]) {
			const r = await get(file);
			await r.text();
			expect(r.status).toBe(404);
		}
		expect((await get("en-1.zip", signIn(MALLORY))).status).toBe(403);
	});

	it("says nothing to silence, and tells what is wrong", async () => {
		start();
		expect(await ask()).toEqual([{ type: "error", reason: "dictation" }]);
		await ai("/script", [{ text: "[en] Yes." }]);
		expect(await ask({ text: " Written by the phone " }, null)).toEqual([
			{ type: "said", role: "user", text: "Written by the phone" },
			{ type: "said", role: "assistant", text: "Yes.", language: "en" },
		]);
		await connect();
		openai.state.heard = " ";
		expect(await ask()).toEqual([{ type: "said", role: "user", text: "" }]);
		openai.state.callStatus = 500;
		expect(await ask()).toEqual([{ type: "error", reason: "dictation" }]);
		expect(await ask({}, null)).toBe(400);
	});

	it("does a plain command too, without a word", async () => {
		start();
		const body = new FormData();
		body.append("request", JSON.stringify({ conversation: crypto.randomUUID(), text: "Flashlight on" }));
		const r = await SELF.fetch(`${BASE}/ask`, { method: "POST", headers: { authorization: `Bearer ${token}` }, body });
		let got = "";
		for await (const piece of r.body!.pipeThrough(new TextDecoderStream())) {
			got += piece;
			const told = piece.split("\n").find((l) => l.includes('"do"'));
			if (told) await report(JSON.parse(told).id, true, "The flashlight is on");
		}
		expect(got.trim().split("\n").map((l) => JSON.parse(l).type)).toEqual(["said", "do"]);
		expect(await (await ai("/steps")).json()).toEqual([]);
	});

	it("reads the language, and leaves out what can't be spoken", () => {
		expect(spoken("[fa] سلام")).toEqual({ text: "سلام", language: "fa" });
		expect(spoken("Plain # text")).toEqual({ text: "Plain  text" });
	});
});

it("cuts a long answer into parts OpenAI takes, never inside a character", () => {
	const text = "سلام 👋 ".repeat(100);
	const parts = split(text);
	expect(parts.join("")).toBe(text);
	expect(Math.max(...parts.map((p) => new TextEncoder().encode(p).length))).toBeLessThanOrEqual(500);
});

it("keeps Coco's own prompt and voice unless the phone chose valid ones", () => {
	const NONE = { apps: [], locked: false };
	const plain = sessionFor("m", { voice: "evil", prompt: "  ", timeZone: "Nowhere/Land" }, NONE);
	expect(plain.instructions).toMatch(/^You are Coco/);
	expect(plain.instructions).toContain("(UTC)");
	expect(plain).not.toHaveProperty("audio");
	expect(sessionFor("m", { prompt: "x".repeat(9000) }, NONE).instructions.length).toBeLessThan(6000);
	expect(sessionFor("m", { languages: ["en", "fa", "evil words", 7] }, NONE).instructions).toContain("set to English, Persian. If");
	expect(plain.instructions).not.toContain("phone is set to");
});

it("knows a plain command from everything else", () => {
	const on = { type: "flashlight", on: true };
	const off = { type: "flashlight", on: false };
	const camera = (mode: string) => ({ type: "camera", mode });
	for (const [said, action] of [
		["Hey Coco, can you turn on the flashlight, please?", on],
		["Turn the flashlight on.", on],
		["Turn on my phone's flashlight", on],
		["torch off", off],
		["چراغ‌قوه رو روشن کن", on],
		["چراغ قوه را خاموش کن.", off],
		["فلش گوشي رو روشن كن", on],
		["Open the camera.", camera("photo")],
		["take a selfie", camera("selfie")],
		["Record a video", camera("video")],
		["دوربین رو باز کن", camera("photo")],
		["Don't turn on the flashlight", undefined],
		["Did you turn on the flashlight?", undefined],
		["Turn on the flashlight in ten minutes", undefined],
		["چراغ قوه رو روشن نکن", undefined],
		["Turn on the", undefined],
	] as const) expect([said, quickAction(said, false)]).toEqual([said, action]);
	expect(quickAction("Open WhatsApp", false)).toBeUndefined(); // it may go on: WhatsApp Business
	expect(quickAction("Open the WhatsApp app.", true)).toEqual({ type: "open_app", name: "whatsapp", exact: true });
	expect(quickAction("اینستاگرام رو باز کن", true)).toEqual({ type: "open_app", name: "اینستاگرام", exact: true });
	expect(quickAction("What time is it?", true)).toBeUndefined();
	expect(quickAction("Flashlight", false)).toBeUndefined(); // "off" may follow
	for (const said of ["Flashlight.", "toggle the flashlight", "چراغ قوه"]) expect([said, quickAction(said, true)]).toEqual([said, { type: "toggle_flashlight" }]);
	for (const said of ["Okay, bye bye!", "Close.", "Okay, that's it for now.", "That's all, thanks", "Goodbye Coco", "خداحافظ", "باشه، بسه"]) expect([said, quickAction(said, true)]).toEqual([said, { type: "close" }]);
	for (const said of ["Close the door", "How do I say goodbye in French?", "that's it, the red one", "stop"]) expect([said, quickAction(said, true)?.type]).toEqual([said, undefined]);
});

describe("conversations", () => {
	const post = (body: object, as = token) => SELF.fetch(`${BASE}/chat`, { method: "POST", headers: { authorization: `Bearer ${as}`, "content-type": "application/json" }, body: JSON.stringify(body) });
	const told = async (r: Response) => (await r.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
	const write = async (conversation: string, text: string) => told(await post({ conversation, text, timeZone: "Asia/Yerevan" }));
	const read = (id: string) => api(`/conversations/${id}`);
	const list = async () => (await api("/conversations")).data.conversations as any[];
	const sumUp = () => runDurableObjectAlarm(env.ASSISTANT.getByName(String(OWNER)));
	const texts = (asked: any) => asked.input.map((i: any) => i.content?.[0].text);
	afterEach(async () => {
		for (const c of await list()) await api(`/conversations/${c.id}`, "DELETE").catch(() => {}); // 204 has no JSON
	});

	it("answers in writing as it is written, with the user's apps, and remembers the conversation", async () => {
		start();
		await connect();
		const id = crypto.randomUUID();
		openai.state.answers = [[calls("birthday__list_people", {})], [says("Sara, **soon**.")], [says("In 3 days.")]];
		expect(await write(id, " Any birthdays? ")).toEqual([
			{ type: "speaking", role: "assistant", text: "Sara, **soon**." },
			{ type: "said", role: "assistant", text: "Sara, **soon**." },
		]);
		expect(openai.seen.asked[0].tools.map((t: any) => t.name)).toEqual([...PHONE.filter((t) => t !== "phone__close"), ...MEMORY, "birthday__list_people", "birthday__add_person", "calendar__delete_event"]);
		await write(id, "When?");
		expect(texts(openai.seen.asked[2])).toEqual(["Any birthdays?", "Sara, **soon**.", "When?"]);
		expect(openai.seen.asked[2].input[1]).toMatchObject({ role: "assistant", content: [{ type: "output_text" }] });
		expect((await read(id)).data).toMatchObject({ id, title: "Any birthdays?", messages: [{ role: "user", text: "Any birthdays?" }, { role: "assistant" }, { role: "user", text: "When?" }, { role: "assistant", text: "In 3 days." }] });
	});

	it("has the phone do things", async () => {
		start();
		await connect();
		openai.state.answers = [[calls("phone__set_timer", { seconds: 60 })], [says("It runs.")]];
		const r = await post({ conversation: crypto.randomUUID(), text: "timer, one minute" });
		let got = "";
		for await (const piece of r.body!.pipeThrough(new TextDecoderStream())) {
			got += piece;
			const line = piece.split("\n").find((l) => l.includes('"do"'));
			if (line) await report(JSON.parse(line).id, true, "The timer is set");
		}
		expect(got).toContain("It runs.");
		expect(openai.seen.asked[1].input.at(-1).output).toBe("The timer is set");
	});

	it("gives a question without an answer back, and keeps what was written before a stop", async () => {
		start();
		const id = crypto.randomUUID();
		expect(await write(id, "Hello?")).toEqual([{ type: "error", reason: "login" }]);
		expect((await read(id)).status).toBe(404);
		await connect();
		openai.state.answers = [[says("First part."), calls("phone__set_timer", { seconds: 60 })]];
		const reader = (await post({ conversation: id, text: "Go" })).body!.getReader();
		for (let got = ""; !got.includes('"do"'); ) got += new TextDecoder().decode((await reader.read()).value);
		await reader.cancel();
		await vi.waitFor(async () => expect((await read(id)).data.messages).toMatchObject([{ text: "Go" }, { role: "assistant", text: "First part." }]));
	});

	it("keeps calls too, also plain commands, and goes on in the other way", async () => {
		start();
		await connect();
		const id = crypto.randomUUID();
		const command = crypto.randomUUID();
		const light = await dial({ conversation: command, locked: true });
		await light.joined();
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "Turn on the flashlight." } });
		await vi.waitFor(async () => expect(await list()).toMatchObject([{ id: command, title: "Turn on the flashlight." }]));
		expect((await read(command)).data.steps).toMatchObject([{ name: "phone__flashlight", input: '{"on":true}' }]);

		openai.state.answers = [[says("Noted: Rex.")]];
		await write(id, "My dog is called Rex");
		openai.state.control = undefined;
		const call = await dial({ conversation: id, locked: false });
		await call.joined();
		expect(openai.seen.calls.at(-1)!.body.session.instructions).not.toContain("flashlight.\n"); // a command is nothing to remember
		expect(openai.seen.calls.at(-1)!.body.session.instructions).toContain("user: My dog is called Rex\nassistant: Noted: Rex.");
		await openai.emit({ type: "turn.done", turn: { role: "user", transcript: "What's his name?" } });
		await openai.emit({ type: "turn.done", turn: { role: "assistant", transcript: "Rex." } });
		await vi.waitFor(async () => expect((await read(id)).data.messages.map((m: any) => m.text)).toEqual(["My dog is called Rex", "Noted: Rex.", "What's his name?", "Rex."]));
	});

	it("sums conversations up, knows them in the next one, and looks them up", async () => {
		start();
		await connect();
		const [cake, boat, now] = [crypto.randomUUID(), crypto.randomUUID(), crypto.randomUUID()];
		openai.state.answers = [[says("Use three eggs.")], [says("خوب است.")]];
		await write(cake, "How do I bake a cake?");
		await write(boat, "قايق بخرم؟");
		openai.state.answers = [[says("Buying a boat\nThe user thinks about a boat.")], [says("**Baking a cake**\nThe user bakes.\nThree eggs.")]];
		await sumUp();
		expect(await list()).toMatchObject([{ id: boat, title: "Buying a boat" }, { id: cake, title: "Baking a cake", summary: "The user bakes. Three eggs." }]);
		const asked = openai.seen.asked.length;
		await sumUp();
		expect(openai.seen.asked).toHaveLength(asked); // nothing new

		const find = (args: object) => calls("memory__find_conversations", args);
		openai.state.answers = [[find({ words: "EGG" })], [find({ words: "قایق" })], [find({ to: "2020-01-01" })], [find({ from: "yesterday" })], [calls("memory__read_conversation", { id: cake })], [says("Three.")]];
		await write(now, "How many eggs was it?");
		expect(openai.seen.asked[asked].instructions).toMatch(/Buying a boat\. The user thinks about a boat\.\n- .*Baking a cake/);
		expect(openai.seen.asked[asked].instructions).not.toContain("How many eggs");
		const outputs = openai.seen.asked.at(-1).input.filter((i: any) => i.type === "function_call_output").map((i: any) => i.output);
		expect(JSON.parse(outputs[0])).toMatchObject([{ id: cake, said: ["assistant: Use three eggs."] }]);
		expect(JSON.parse(outputs[1])).toMatchObject([{ id: boat }]);
		expect(outputs[2]).toBe("Nothing found");
		expect(outputs[3]).toContain("Write days like");
		expect(outputs[4]).toMatch(/user: How do I bake a cake\?\n.*assistant: Use three eggs\./);

		// By voice it knows them only on an unlocked phone.
		for (const locked of [false, true]) {
			openai.state.control = undefined;
			await (await dial({ locked })).joined();
			expect(openai.seen.calls.at(-1)!.body.session.instructions.includes("Baking a cake")).toBe(!locked);
		}
	});

	it("deletes for good, page by page, and shows nobody else's", async () => {
		start();
		await connect();
		const ids = [crypto.randomUUID(), crypto.randomUUID()];
		for (const id of ids) {
			openai.state.answers = [[says("Yes.")]];
			await write(id, "Secret plan?");
			await new Promise((r) => setTimeout(r, 2));
		}
		const [latest] = await list();
		expect(latest.id).toBe(ids[1]);
		expect((await api(`/conversations?before=${latest.updatedAt}`)).data.conversations.map((c: any) => c.id)).toEqual([ids[0]]);
		expect((await api("/conversations", "GET", signIn(ALICE))).data).toEqual({ conversations: [] });
		expect((await api(`/conversations/${ids[0]}`, "GET", signIn(ALICE))).status).toBe(404);
		const gone = await SELF.fetch(`${BASE}/conversations/${ids[0]}`, { method: "DELETE", headers: { authorization: `Bearer ${token}` } });
		expect(gone.status).toBe(204);
		expect((await list()).map((c) => c.id)).toEqual([ids[1]]);
		openai.state.answers = [[calls("memory__find_conversations", { words: "secret" })], [says("Once.")]];
		await write(crypto.randomUUID(), "What did I ask?");
		expect(JSON.parse(openai.seen.asked.at(-1).input.at(-1).output).map((c: any) => c.id)).toEqual([ids[1]]);
		for (const bad of [{ text: "x" }, { conversation: "1", text: "x" }, { conversation: ids[1], text: " " }]) expect((await post(bad)).status).toBe(400);
	});
});
