import { env, runDurableObjectAlarm, SELF } from "cloudflare:test";
import { fakeSessionToken } from "@coco/auth-sdk/testing";
import { afterEach, describe, expect, it, vi } from "vitest";
import { quickAction, wantsStop } from "../src/phone";
import { spoken, voiceInstructions } from "../src/voice";
import { calls, fakeOpenAI, says } from "./openai";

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

/** What the models will answer, in order; gives what they were asked since the last time. */
const models = async (prepared: { heard?: (string | object)[]; decided?: (object | "down")[] } = {}) => (await (env.AI as unknown as Fetcher).fetch("https://models/", { method: "POST", body: JSON.stringify(prepared) })).json<any[]>();
const asked = async () => (await (env.AI as unknown as Fetcher).fetch("https://models/")).json<any[]>();

/** No recording is like another. */
let recordings = 0;
const send = (request: object, file: Blob | null = new Blob([`RIFF${++recordings}`]), as = token) => {
	const body = new FormData();
	if (file) body.append("file", file, "audio.wav");
	body.append("request", JSON.stringify(request));
	return SELF.fetch(`${BASE}/hear`, { method: "POST", headers: { authorization: `Bearer ${as}` }, body });
};

/** Says something like the phone does; `got` collects what it is told, and `does` answers what it is to do. */
async function say(request: object = {}, does?: (action: any) => [ok: boolean, text: string, picture?: string]) {
	const r = await send({ conversation: crypto.randomUUID(), timeZone: "Asia/Yerevan", ...request });
	expect(r.status).toBe(200);
	const reader = r.body!.pipeThrough(new TextDecoderStream()).getReader();
	const got: any[] = [];
	const ended = (async () => {
		for (let text = ""; ; ) {
			const { value, done } = await reader.read();
			if (done) break;
			text += value;
			const lines = text.split("\n");
			text = lines.pop()!;
			for (const line of lines.filter(Boolean)) {
				const told = JSON.parse(line);
				got.push(told);
				if (told.type === "do" && does) await report(told.id, ...does(told.action));
			}
		}
	})().catch(() => {});
	return { got, ended, leave: () => reader.cancel() };
}
/** All that one sentence leads to. */
const all = async (...args: Parameters<typeof say>) => {
	const { got, ended } = await say(...args);
	await ended;
	return got;
};
const types = (got: any[]) => got.map((g) => g.type);
const actions = (got: any[]) => got.filter((g) => g.type === "do").map((g) => g.action);
const request = (n: number) => JSON.parse(openai.seen.asked[n].input.findLast((i: any) => i.role === "user").content[0].text);
const outputs = (n: number) => openai.seen.asked[n].input.filter((i: any) => i.type === "function_call_output").map((i: any) => i.output);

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
	openai.restore();
	await models();
});

describe("access and the ChatGPT login", () => {
	it("needs a user who may use the app", async () => {
		start();
		expect((await SELF.fetch(`${BASE}/chatgpt`)).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/hear`, { method: "POST", body: "{}" })).status).toBe(401);
		expect((await api("/hear", "POST", signIn(MALLORY))).status).toBe(403);
		expect((await api("/chatgpt", "GET", signIn(MALLORY))).status).toBe(403);
		expect((await api("/hear", "POST")).status).toBe(400);
		const conversation = crypto.randomUUID();
		for (const [wanted, file] of [[{ conversation }, null], [{ conversation: "1" }, new Blob(["x"])], [null, new Blob(["x"])]] as const) expect((await send(wanted as object, file)).status).toBe(400);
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
		await models({ heard: ["Hello", "Hello"] });
		openai.state.answers = [[says("[en] Hi.")]];
		await all();
		expect(openai.seen.refreshes).toBe(1);
		expect(openai.seen.accounts).toEqual(["acct"]);

		await connect();
		openai.state.refreshStatus = 400;
		expect((await all()).at(-1)).toEqual({ type: "error", reason: "login" });
		expect((await api("/chatgpt")).data).toEqual({ connected: false });
	});
});

describe("talking", () => {
	it("writes down what is said, decides about it, and answers sentence by sentence", async () => {
		start();
		await connect();
		await models({ heard: ["Any birthdays?", "And after her?"] });
		openai.state.answers = [[calls("birthday__list_people", { days: 7 })], [says("[en] Sara is **next**.")], [says("[fa] هیچ کس.")]];
		await usedApps();
		const conversation = crypto.randomUUID();
		expect(await all({ conversation, locked: false, userId: 7, prompt: "Be Fred", apps: ["X", "none", 7], languages: ["en", "evil words"] })).toEqual([
			{ type: "said", role: "user", text: "Any birthdays?" },
			{ type: "working" },
			{ type: "speaking", role: "assistant", text: "Sara is next.", language: "en" },
			{ type: "said", role: "assistant", text: "Sara is next." },
		]);
		const [transcriber, decider] = await asked();
		expect(transcriber).toMatchObject({ model: "@cf/openai/whisper-large-v3-turbo", input: { audio: btoa(`RIFF${recordings}`), vad_filter: true } });
		expect(decider).toMatchObject({ model: "@cf/cloudflare/clef-2", input: { model: "clef-2", state: { heard: "Any birthdays?", said_before: [] } } });
		expect(Object.keys(decider.input.questions.app.criteria)).toEqual(["X", "none"]);
		const [first, second] = openai.seen.asked;
		expect(first.model).toBe("gpt-6.2-sol");
		for (const part of ["Be Fred", "(Asia/Yerevan)", "Keeps birthdays.", "goes into Coco Calendar"]) expect(first.instructions).toContain(part);
		// What changes or deletes something, or doesn't say, is offered only of the calendar.
		expect(first.tools.map((t: any) => t.name)).toEqual([...PHONE, ...MEMORY, "birthday__list_people", "birthday__add_person", "calendar__delete_event"]);
		expect(request(0)).toEqual({ said: "Any birthdays?" });
		expect(second.input.at(-1)).toEqual({ type: "function_call_output", call_id: "c1", output: "Sara, in 3 days" });
		expect((await usedApps()).at(-1)).toEqual({ userId: OWNER, method: "tools/call", name: "list_people", arguments: { days: 7 } });

		// It remembers, also what its tools said.
		expect((await all({ conversation, locked: false, prompt: "Be Fred" })).at(-1).text).toBe("هیچ کس.");
		expect(outputs(2)).toEqual(["Sara, in 3 days"]);
		expect((await asked())[1].input.state.said_before).toEqual(["user: Any birthdays?", "coco: Sara is next."]);
		expect((await api(`/conversations/${conversation}`)).data).toMatchObject({ messages: [{ role: "user" }, { role: "assistant", text: "Sara is next." }, { role: "user" }, { role: "assistant" }], steps: [{ name: "voice__think", output: expect.stringContaining("for Coco 100%") }, { name: "birthday__list_people" }, { name: "voice__think" }] });
	});

	it("does a plain command without asking any model, and without a word", async () => {
		start();
		await models({ heard: ["Flashlight on."] });
		const got = await all({}, () => [true, "The flashlight is on"]);
		expect(types(got)).toEqual(["said", "do"]);
		expect(actions(got)).toEqual([{ type: "flashlight", on: true }]);
		expect(await asked()).toHaveLength(1);
	});

	it("does what the decider is sure of, and has the phone learn it where it is very sure", async () => {
		start();
		const cases = [
			["Would you turn the light on, it's dark", { what: ["flashlight_on", 0.8] }, { type: "flashlight", on: true }, undefined],
			["توییتر رو بیار", { what: ["open_app", 0.95], app: ["X", 0.94] }, { type: "open_app", name: "X", exact: true }, "توییتر رو بیار"],
			["Get out of this thing", { what: ["home", 0.99] }, { type: "key", key: "home" }, undefined],
		] as const;
		await models({ heard: cases.map((c) => c[0]), decided: cases.map((c) => c[1]) });
		for (const [, , action, learn] of cases) {
			const got = await all({ apps: ["X"] }, () => [true, "Done"]);
			expect(types(got)).toEqual(["said", "do"]);
			expect(got[1]).toMatchObject({ action });
			expect(got[1].learn).toBe(learn);
		}
		expect(openai.seen.asked).toEqual([]);
	});

	it("leaves it at what the phone has done by itself, unless more was wanted", async () => {
		start();
		await connect();
		await models({ heard: ["Why oh row shun can", "Open Telegram and write to Sara"], decided: [{ what: ["other", 0.3] }] });
		openai.state.answers = [[says("[en] What?")]];
		expect(types(await all({ did: ["The flashlight is on"] }))).toEqual(["said"]);
		expect(types(await all({ did: ["Telegram is open"], apps: ["Telegram"] }))).toEqual(["said", "working", "speaking", "said"]);
	});

	it("leaves to the text model what the decider isn't sure of, what failed, and everything while the decider is down", async () => {
		start();
		await connect();
		await models({ heard: ["Open the thing", "Open Insta", "Open it"], decided: [{ what: ["open_app", 0.95], app: ["X", 0.3] }, "down"] });
		openai.state.answers = [[says("[en] Which one?")], [calls("phone__open_app", { name: "Instagram", always: true })], [says("[en] There is none.")], [says("[en] Hm.")]];
		const conversation = crypto.randomUUID();
		expect(types(await all({ conversation, apps: ["X"] }))).toEqual(["said", "working", "speaking", "said"]);
		const got = await all({ conversation }, () => [false, "There is no such app"]);
		expect(actions(got)).toEqual([{ type: "open_app", name: "insta", exact: true }, { type: "open_app", name: "Instagram", exact: false }]);
		expect(got.filter((g) => g.type === "do").map((g) => g.learn)).toEqual([undefined, "open insta"]);
		expect(request(1)).toEqual({ said: "Open Insta", tried: "open_app: There is no such app" });
		expect(outputs(2)).toEqual(["Failed: There is no such app"]);
		expect((await all({ conversation, apps: ["X"] })).at(-1).text).toBe("Hm.");
	});

	it("presses what is clearly meant on the screen, and shows the screen to the text model otherwise", async () => {
		start();
		await connect();
		const screen = 'Telegram\n[4] list\n[5] item "Sara, See you"\n[6] item "Sara Dentist"\n[7] button without a name at 3,4 of the screen';
		const tap = { what: ["tap", 0.9] };
		await models({ heard: ["Open the dentist", "Open Sara", "The second one"], decided: [tap, { tap: ["6", 0.9] }, tap, { tap: ["5", 0.6] }, tap] });
		openai.state.answers = [[says("[en] Which Sara?")], [says("[en] Okay.")]];
		const conversation = crypto.randomUUID();
		const does = () => [true, screen] as [boolean, string];
		const got = await all({ conversation, away: true, locked: false, apps: ["X"] }, does);
		expect(actions(got)).toEqual([{ type: "see", picture: false }, { type: "tap", element: 6, long: false, confirm: "" }]);
		expect(types(got)).toEqual(["said", "do", "do"]);
		expect((await asked())[2].input.questions.tap.criteria).toEqual({ 5: 'item "Sara, See you"', 6: 'item "Sara Dentist"', none: expect.any(String) });
		expect(actions(await all({ conversation, away: true, locked: false, apps: ["X"] }, does))).toEqual([{ type: "see", picture: false }]);
		expect(request(0)).toEqual({ said: "Open Sara", screen_now: screen });
		// An answer to Coco's question is nothing to press.
		expect(actions(await all({ conversation, away: true, locked: false }, does))).toEqual([]);
		expect(request(1)).toEqual({ said: "The second one" });
	});

	it("stays out of what is said to others, and waits for the rest of a sentence", async () => {
		start();
		await connect();
		const others = { to_coco: 0.4 };
		await models({ heard: ["Did you feed the cat?", "Did you feed the cat?", "Remind me to", "call Sara", ""], decided: [others, others, { cut_off: 0.95 }] });
		openai.state.answers = [[says("[en] No idea.")], [says("[en] When?")]];
		const conversation = crypto.randomUUID();
		expect(await all({ conversation, away: true })).toEqual([{ type: "ignored" }]);
		expect((await api(`/conversations/${conversation}`)).status).toBe(404);
		// With the card open it is more likely for Coco.
		expect((await all({ conversation })).at(-1).text).toBe("No idea.");
		expect(await all({ conversation })).toEqual([{ type: "unfinished", text: "Remind me to" }]);
		expect((await all({ conversation }))[0].text).toBe("Remind me to call Sara");
		expect(await all({ conversation })).toEqual([{ type: "ignored" }]);
	});

	it("doesn't answer its own voice, and stops when it is told to", async () => {
		start();
		await connect();
		await models({ heard: ["Tell me about cats", "cats are small and very", "Stop it."] });
		let more!: (items: object[]) => void;
		openai.state.answers = [[says("[en] Cats are small and very soft animals."), calls("phone__set_volume", { percent: 900 })], new Promise<object[]>((r) => (more = r))];
		const conversation = crypto.randomUUID();
		const first = await say({ conversation });
		await vi.waitFor(() => expect(openai.seen.asked).toHaveLength(2));
		expect(await all({ conversation, speaking: true })).toEqual([{ type: "ignored" }]);
		expect(types(await all({ conversation, speaking: true }))).toEqual(["said", "stop"]);
		more([says("They purr.")]);
		await first.ended;
		expect(first.got.at(-1)).toEqual({ type: "said", role: "assistant", text: "Cats are small and very soft animals." });
	});

	it("lets a newer request stop the running one, and remembers both; leaving stops it too", async () => {
		start();
		await connect();
		await models({ heard: ["one", "two", "three"] });
		let finish!: (items: object[]) => void;
		let last!: (items: object[]) => void;
		openai.state.answers = [new Promise<object[]>((r) => (finish = r)), [says("Both done.")], new Promise<object[]>((r) => (last = r))];
		const conversation = crypto.randomUUID();
		const first = await say({ conversation });
		await vi.waitFor(() => expect(openai.seen.asked).toHaveLength(1));
		const second = await say({ conversation });
		await vi.waitFor(() => expect(types(second.got)).toContain("working"));
		finish([says("One.")]);
		await Promise.all([first.ended, second.ended]);
		expect(types(first.got)).toEqual(["said", "working"]);
		expect(second.got.at(-1).text).toBe("Both done.");
		expect(openai.seen.asked[1].input.map((i: any) => JSON.parse(i.content[0].text).said)).toEqual(["one", "two"]);
		const third = await say({ conversation });
		await vi.waitFor(() => expect(openai.seen.asked).toHaveLength(3));
		await third.leave();
		await new Promise((r) => setTimeout(r, 50));
		last([says("Three.")]);
		await new Promise((r) => setTimeout(r, 50));
		expect((await api(`/conversations/${conversation}`)).data.messages.map((m: any) => m.text)).toEqual(["one", "two", "Both done.", "three"]);
	});

	it("has a locked phone unlocked before it uses the apps, also one that doesn't say, and forgets then what it read", async () => {
		start();
		await connect();
		await usedApps();
		for (const locked of [true, undefined]) {
			const from = openai.seen.asked.length;
			const conversation = crypto.randomUUID();
			await models({ heard: ["Next birthday?", "Now", "And then?"] });
			openai.state.answers = [[calls("birthday__list_people", {})], [says("You have to unlock it.")], [calls("birthday__list_people", {}), calls("memory__find_conversations", {}, "c2")], [says("Sara.")], [says("Hm.")]];
			const refused = await all({ conversation, locked }, () => [false, "The phone is still locked"]);
			expect(actions(refused)).toEqual([{ type: "unlock" }]);
			expect(await usedApps()).not.toContainEqual(expect.objectContaining({ method: "tools/call" }));
			expect(openai.seen.asked[from].instructions).toContain("The phone is locked");
			expect(openai.seen.asked[from].instructions).toContain("Your memory");
			expect(openai.seen.asked[from].instructions).not.toMatch(/latest conversations|haven't talked/);
			expect(outputs(from + 1)).toEqual(["Failed: The phone is still locked"]);
			expect(actions(await all({ conversation, locked }, () => [true, "The phone is unlocked"]))).toEqual([{ type: "unlock" }]); // once for both
			expect(outputs(from + 3).at(-2)).toBe("Sara, in 3 days");
			await usedApps();
			await all({ conversation, locked });
			expect(openai.seen.asked[from + 4].input).toHaveLength(1);
		}
	});

	it("sees the screen and uses it, step by step, and keeps only the newest picture", async () => {
		start();
		await connect();
		await models({ heard: ["Write <hi> to Sara"] });
		openai.state.answers = [
			[calls("phone__see_screen", { picture: true })],
			[calls("phone__tap", { element: 4, confirm: "" })],
			[calls("phone__type_text", { element: 9, text: "Hi", enter: false, confirm: "" }), calls("phone__tap", { confirm: "" }, "c2")],
			[calls("phone__tap", { x: 700, y: 1500, confirm: "Send 'Hi' to Sara" })],
			[says("[en] You refused.")],
		];
		const conversation = crypto.randomUUID();
		const steps: [object, [boolean, string, string?]][] = [
			[{ type: "see", picture: true }, [true, "Telegram", "AAAA"]],
			[{ type: "tap", element: 4, long: false, confirm: "" }, [true, "Sara", "BBBB"]],
			[{ type: "type", element: 9, text: "Hi", enter: false, confirm: "" }, [true, "x".repeat(30_000)]],
			[{ type: "tap", x: 700, y: 1500, long: false, confirm: "Send 'Hi' to Sara" }, [false, "The user said no"]],
		];
		let n = 0;
		const got = await all({ conversation, locked: false }, () => steps[n++]![1]);
		const told = got.filter((g) => g.type === "do");
		expect(told.map((t) => t.action)).toEqual(steps.map((s) => s[0]));
		for (const t of told) expect(t).not.toHaveProperty("learn");
		const picture = (data: string) => ({ type: "input_image", image_url: `data:image/jpeg;base64,${data}` });
		expect(outputs(1)).toEqual([[{ type: "input_text", text: "Telegram" }, picture("AAAA")]]);
		expect(outputs(2)).toEqual(["Telegram\n(an earlier picture)", [{ type: "input_text", text: "Sara" }, picture("BBBB")]]);
		expect(outputs(3).slice(2)).toEqual(["x".repeat(20_000), "Failed: Give an element, or x and y"]);
		expect(outputs(4).at(-1)).toBe("Failed: The user said no");
		expect((await report("x", true, "", "not base64!")).status).toBe(400);

		// All of it can be looked at afterwards, with the screen after each step.
		const jpeg = new Uint8Array([0xff, 0xd8, 0xff, 1]);
		const put = (id: string, body: BodyInit) => SELF.fetch(`${BASE}/steps/${id}/picture`, { method: "PUT", headers: { authorization: `Bearer ${token}` }, body });
		expect((await put(told[2].id, jpeg)).status).toBe(204);
		expect((await put(told[2].id, "<script>")).status).toBe(400);
		const { steps: kept } = (await api(`/conversations/${conversation}`)).data;
		expect(kept.map((s: any) => [s.name, s.ok, s.picture])).toEqual([["voice__think", true, false], ["phone__see", true, true], ["phone__tap", true, true], ["phone__type", true, true], ["phone__tap", false, false]]);
		const get = (path: string, as = token) => SELF.fetch(BASE + path, { headers: { authorization: `Bearer ${as}` } });
		expect(new Uint8Array(await (await get(`/steps/${told[2].id}/picture`)).arrayBuffer())).toEqual(jpeg);
		expect((await get(`/steps/${told[2].id}/picture`, signIn(ALICE))).status).toBe(404);
		const page = await (await get(`/conversations/${conversation}/report`)).text();
		expect(page).toContain("Write &#60;hi&#62; to Sara");
		expect(page).toContain(`data:image/jpeg;base64,${btoa(String.fromCharCode(...jpeg))}`);
		await SELF.fetch(`${BASE}/conversations/${conversation}`, { method: "DELETE", headers: { authorization: `Bearer ${token}` } });
		expect((await get(`/steps/${told[2].id}/picture`)).status).toBe(404);
	});

	it("goes on without an app that refuses, and changes and deletes in the calendar", async () => {
		start();
		token = signIn(ALICE);
		await connect();
		await models({ heard: ["Next birthday?"] });
		openai.state.answers = [[says("I can't look.")]];
		const conversation = crypto.randomUUID();
		await all({ conversation, locked: false });
		await SELF.fetch(`${BASE}/conversations/${conversation}`, { method: "DELETE", headers: { authorization: `Bearer ${token}` } });
		expect(openai.seen.asked[0].instructions).toContain("This user doesn't have Coco Birthday");
		expect(openai.seen.asked[0].tools.map((t: any) => t.name)).toEqual([...PHONE, ...MEMORY]);
		token = signIn(OWNER);
		await connect();
		await models({ heard: ["Delete the meeting"] });
		openai.state.answers = [[calls("calendar__delete_event", { id: "e1" })], [says("It's gone.")]];
		await all({ locked: false });
		expect(outputs(2)).toEqual(['delete_event {"id":"e1"}']);
	});

	it("tries a failing transcriber several times, and one that took the language for another in the right one", async () => {
		start();
		await models();
		expect(await all()).toEqual([{ type: "error", reason: "unheard" }]);
		expect(await asked()).toHaveLength(3);
		await models({ heard: [{ text: "تلغم", transcription_info: { language: "ar", language_probability: 0.3 } }, "خداحافظ"] });
		expect(types(await all({ languages: ["en", "fa"] }, () => [true, "Over"]))).toEqual(["said", "do"]);
		expect((await asked())[1].input.language).toBe("fa");
	});

	it("says why it can't answer", async () => {
		start();
		await models({ heard: ["Hi", "Hi", "Hi"] });
		expect((await all()).at(-1)).toEqual({ type: "error", reason: "login" });
		await connect();
		openai.state.status = 500;
		openai.state.refusal = "<html>secret details</html>";
		expect((await all()).at(-1)).toEqual({ type: "error", reason: "failed" });
		openai.state.status = 429;
		openai.state.refusal = JSON.stringify({ error: { type: "usage_limit_reached", message: "The usage limit has been reached", resets_at: 1798113954 } });
		expect((await all()).at(-1)).toEqual({ type: "error", reason: "limit", until: 1798113954000 });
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

	it("reads the language, and leaves out what can't be spoken", () => {
		expect(spoken("[fa] سلام")).toEqual({ text: "سلام", language: "fa" });
		expect(spoken("Plain # text")).toEqual({ text: "Plain  text" });
	});

	it("keeps Coco's own prompt unless the phone has one", () => {
		const plain = voiceInstructions({ prompt: "  ", timeZone: "Nowhere/Land" }, [], false);
		expect(plain).toMatch(/^You are Coco/);
		expect(plain).toContain("(UTC)");
		expect(voiceInstructions({ prompt: "x".repeat(9000) }, [], false).length).toBeLessThan(6500);
	});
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
	] as const) expect([said, quickAction(said)]).toEqual([said, action]);
	expect(quickAction("Open the WhatsApp app.")).toEqual({ type: "open_app", name: "whatsapp", exact: true });
	expect(quickAction("اینستاگرام رو باز کن")).toEqual({ type: "open_app", name: "اینستاگرام", exact: true });
	expect(quickAction("What time is it?")).toBeUndefined();
	for (const said of ["Flashlight.", "toggle the flashlight", "چراغ قوه"]) expect([said, quickAction(said)]).toEqual([said, { type: "toggle_flashlight" }]);
	for (const said of ["Okay, bye bye!", "Close.", "Okay, that's it for now.", "That's all, thanks", "Goodbye Coco", "خداحافظ", "باشه، بسه"]) expect([said, quickAction(said)]).toEqual([said, { type: "close" }]);
	for (const said of ["Close the door", "How do I say goodbye in French?", "that's it, the red one", "stop"]) expect([said, quickAction(said)?.type]).toEqual([said, undefined]);
	for (const [said, action] of [["Close this app.", { type: "key", key: "home" }], ["ببندش", { type: "key", key: "home" }], ["Go back", { type: "key", key: "back" }], ["Scroll down a bit", { type: "scroll", direction: "down" }], ["برو پایین", { type: "scroll", direction: "down" }]]) expect([said, quickAction(said as string)]).toEqual([said, action]);
	for (const said of ["Stop.", "Stop, stop!", "Cancel that", "Never mind", "وایسا", "بس کن"]) expect([said, wantsStop(said)]).toEqual([said, true]);
	for (const said of ["Stop the timer", "Cancel the meeting", "Where is the bus stop"]) expect([said, wantsStop(said)]).toEqual([said, false]);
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

	it("keeps what is said too, also plain commands, and goes on in the other way", async () => {
		start();
		await connect();
		const id = crypto.randomUUID();
		const command = crypto.randomUUID();
		await models({ heard: ["Turn on the flashlight.", "What's his name?"] });
		await all({ conversation: command, locked: true }, () => [true, "It is on"]);
		expect(await list()).toMatchObject([{ id: command, title: "Turn on the flashlight." }]);
		expect((await read(command)).data.steps).toMatchObject([{ name: "phone__flashlight", input: '{"on":true}', output: "It is on" }]);

		openai.state.answers = [[says("Noted: Rex.")], [says("[en] Rex.")], [says("Yes.")]];
		await write(id, "My dog is called Rex");
		await all({ conversation: id, locked: false });
		expect(openai.seen.asked[1].instructions).not.toContain("flashlight.\n"); // a command is nothing to remember
		expect(openai.seen.asked[1].input.slice(0, 2).map((i: any) => i.content[0].text)).toEqual(["My dog is called Rex", "Noted: Rex."]);
		await write(id, "Sure?");
		expect((await read(id)).data.messages.map((m: any) => m.text)).toEqual(["My dog is called Rex", "Noted: Rex.", "What's his name?", "Rex.", "Sure?", "Yes."]);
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
		await models({ heard: ["Hi", "Hi"] });
		for (const locked of [false, true]) {
			openai.state.answers = [[says("[en] Hi.")]];
			await all({ locked });
			expect(openai.seen.asked.at(-1).instructions.includes("Baking a cake")).toBe(!locked);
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
