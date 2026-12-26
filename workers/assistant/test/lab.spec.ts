import { env } from "cloudflare:workers";
import { SELF } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { calls, fakeOpenAI, says } from "./openai";

const models = env.AI as unknown as { set(answers: object): Promise<void>; asked(): Promise<{ model: string; sound: boolean; state: any }[]> };
const URL = "https://lab.test";
const headers = (user = 1) => ({ authorization: `Bearer test-token-${user}` });
const api = (path: string, init: RequestInit = {}, user = 1) => SELF.fetch(`${URL}/api${path}`, { ...init, headers: { ...headers(user), ...init.headers } });
const post = (path: string) => api(path, { method: "POST" });
const id = "00000000-0000-4000-8000-000000000001";

const form = (asked: object, sound?: string) => {
	const body = new FormData();
	body.append("asked", JSON.stringify(asked));
	if (sound) body.append("file", new File([sound], "audio.wav", { type: "audio/wav" }));
	return body;
};
/** What the setups make of a sentence, in the order they did. */
async function hear(asked: object, sound?: string): Promise<any[]> {
	const r = await api("/hear", { method: "POST", body: form({ apps: ["Telegram"], ...asked }, sound) });
	expect(r.status).toBe(200);
	return (await r.text()).split("\n").filter(Boolean).map((l) => JSON.parse(l));
}
const decided = (all: any[], setup: string) => all.find((m) => m.type === "decided" && m.setup === setup);
const answers = (want: [string, number], { forCoco = 0.9, cutOff = 0, app = ["none", 0.9] as [string, number], tap }: { forCoco?: number; cutOff?: number; app?: [string, number]; tap?: [string, number] } = {}) => {
	const choice = ([choice, confidence]: [string, number]) => ({ choice, confidence });
	return { answers: { to_coco: { noul: forCoco }, cut_off: { noul: cutOff }, want: choice(want), app: choice(app), ...(tap && { tap: choice(tap) }) } };
};
const WHISPER = "@cf/openai/whisper-large-v3-turbo";
const NOVA = "@cf/deepgram/nova-3";
const CLEF2 = "@cf/cloudflare/clef-2";
const OMNI = "@cf/cloudflare/clef-omni";
const heardByNova = (transcript: string) => ({ results: { channels: [{ alternatives: [{ transcript }] }] } });

let openai: ReturnType<typeof fakeOpenAI>;
beforeEach(() => (openai = fakeOpenAI()));
afterEach(() => openai.restore());

describe("who may use it", () => {
	it("asks for a sign-in", async () => {
		expect((await SELF.fetch(URL, { redirect: "manual" })).headers.get("location")).toBe("/login");
		expect((await SELF.fetch(`${URL}/api/lab`)).status).toBe(401);
		expect((await api("/lab", {}, 5)).status).toBe(403);
		const page = await SELF.fetch(URL, { headers: headers() });
		expect(await page.text()).toContain("Start listening");
		expect(page.headers.get("permissions-policy")).toContain("microphone=(self)");
	});
});

describe("a sentence", () => {
	it("goes to every setup, and is written down once by each ear", async () => {
		await models.set({ [WHISPER]: { text: " Open Telegram. " }, [NOVA]: heardByNova("open telegram"), [CLEF2]: answers(["open_app", 0.9], { app: ["Telegram", 0.8] }), [OMNI]: answers(["open_app", 0.5], { app: ["Telegram", 0.8] }) });
		const all = await hear({ setups: ["whisper-clef2", "nova-clef2", "omni", "whisper-jev"], follow: "whisper-clef2" }, "RIFF");
		expect(all.filter((m) => m.type === "written")).toHaveLength(2);
		expect(decided(all, "whisper-clef2")).toMatchObject({ does: "open_app:Telegram", text: "Open Telegram.", forCoco: 0.9 });
		expect(decided(all, "nova-clef2")).toMatchObject({ does: "open_app:Telegram", text: "open telegram" });
		expect(decided(all, "omni").does).toBe("think");
		expect(all).toContainEqual(expect.objectContaining({ type: "failed", setup: "whisper-jev", reason: "no such model" }));
		const asked = await models.asked();
		expect(asked.find((a) => a.model === OMNI)).toMatchObject({ sound: true });
		expect(asked.find((a) => a.model === CLEF2)).toMatchObject({ sound: false, state: { heard: expect.any(String) } });
	});

	it("is decided by how sure the model is", async () => {
		const does = async (answer: object, more = {}) => {
			await models.set({ [CLEF2]: answer });
			return decided(await hear({ setups: ["whisper-clef2"], text: "hm", ...more }), "whisper-clef2").does;
		};
		expect(await does(answers(["back", 0.9], { forCoco: 0.2 }))).toBe("ignore");
		expect(await does(answers(["back", 0.9], { forCoco: 0.2 }), { forCoco: 0.1 })).toBe("back");
		expect(await does(answers(["other", 0.9], { cutOff: 0.9 }))).toBe("unfinished");
		expect(await does(answers(["back", 0.6]))).toBe("think");
		expect(await does(answers(["back", 0.6]), { sure: 0.5 })).toBe("back");
		expect(await does(answers(["open_app", 0.9]))).toBe("think");
		expect(await does(answers(["tap", 0.9], { tap: ["2", 0.9] }), { screen: ["Sara", "Send"] })).toBe("tap:2");
	});

	it("is left to the second setup if the first isn't sure, and to nobody if nothing was said", async () => {
		await models.set({ [WHISPER]: { text: "Go back" }, [CLEF2]: answers(["back", 0.9]), [OMNI]: answers(["back", 0.4]) });
		expect(decided(await hear({ setups: ["omni-first"] }, "RIFF"), "omni-first")).toMatchObject({ does: "back", by: "Whisper, Clef 2", text: "Go back" });
		await models.set({ [WHISPER]: { text: "Go back" }, [OMNI]: answers(["back", 0.9]) });
		expect(decided(await hear({ setups: ["omni-first"] }, "RIFF"), "omni-first").by).toBeUndefined();
		await models.set({ [WHISPER]: { text: "برگرد" }, [NOVA]: heardByNova("Barghard"), [CLEF2]: answers(["back", 0.4]) });
		expect(decided(await hear({ setups: ["nova-first"] }, "RIFF"), "nova-first")).toMatchObject({ does: "think", text: "برگرد", by: "Whisper, Clef 2" });
		await models.set({ [WHISPER]: { text: "Why?" }, [NOVA]: heardByNova("Why?"), [CLEF2]: answers(["other", 0.9]) });
		expect(decided(await hear({ setups: ["nova-first"] }, "RIFF"), "nova-first").by).toBeUndefined();
		await models.set({ [WHISPER]: { text: "" } });
		expect(decided(await hear({ setups: ["whisper-clef2"] }, "RIFF"), "whisper-clef2").does).toBe("ignore");
	});

	it("is answered by ChatGPT for the setup that is followed", async () => {
		await models.set({ [CLEF2]: answers(["other", 0.9]) });
		const asked = { setups: ["whisper-clef2", "nova-clef2"], follow: "nova-clef2", text: "Wake me at seven", before: [{ role: "assistant", text: "Hi." }], effort: "none" };
		expect(await hear(asked)).toContainEqual({ type: "unanswered", reason: expect.stringContaining("Connect ChatGPT") });
		expect(await (await post("/chatgpt/connect")).json()).toMatchObject({ userCode: "ABCD-EFGHI" });
		openai.state.approved = true;
		expect(await (await post("/chatgpt/poll")).json()).toEqual({ connected: true });

		openai.state.answers = [[calls("alarm", { at: "2027-01-01T07:00", title: "Up" })], [says("It rings at seven.")]];
		const all = await hear(asked);
		expect(all.filter((m) => ["uses", "says", "answered"].includes(m.type))).toMatchObject([{ tool: "alarm", args: { title: "Up" } }, { text: "It rings at seven." }, { type: "answered" }]);
		expect(openai.seen.asked[0]).toMatchObject({ model: "gpt-6.2-sol", reasoning: { effort: "none" } });
		expect(openai.seen.asked[0].input.map((i: any) => i.content[0].text)).toEqual(["Hi.", "Wake me at seven"]);

		openai.state.status = 429;
		openai.state.refusal = '{"error":{"type":"usage_limit_reached"}}';
		expect(await hear(asked)).toContainEqual({ type: "unanswered", reason: expect.stringContaining("used up") });
		await api("/chatgpt", { method: "DELETE" });
		expect(await (await api("/lab")).json()).toMatchObject({ connected: false });
	});

	it("must be one", async () => {
		const status = async (asked: object, sound?: string) => (await api("/hear", { method: "POST", body: form(asked, sound) })).status;
		expect(await status({ setups: ["whisper-clef2"] })).toBe(400);
		expect(await status({ setups: ["nothing"], text: "Hi" })).toBe(400);
		expect(await status({ setups: ["omni"] }, "x".repeat(1_960_000))).toBe(413);
		expect((await api("/hear", { method: "POST", body: "{}" })).status).toBe(400);
	});
});

describe("kept sentences", () => {
	const keep = (should: string, sound?: string) => api(`/samples/${id}`, { method: "PUT", body: form({ should, text: "Go back" }, sound) });

	it("are kept with their sound, tried again and removed", async () => {
		expect((await keep("back", "RIFF")).status).toBe(204);
		expect((await keep("home")).status).toBe(204); // only what it should do changes
		expect(((await (await api("/lab")).json()) as any).samples).toMatchObject([{ id, should: "home", text: "Go back" }]);
		expect(await (await api(`/samples/${id}/recording`)).text()).toBe("RIFF");
		await models.set({ [OMNI]: answers(["other", 0.9]) });
		const all = await hear({ setups: ["omni"], follow: "omni", sample: id });
		expect(all.map((m) => m.type)).toEqual(["decided"]); // and not answered
		expect((await models.asked())[0].sound).toBe(true);
		await api(`/samples/${id}`, { method: "DELETE" });
		expect((await api(`/samples/${id}/recording`)).status).toBe(404);
		expect((await api("/hear", { method: "POST", body: form({ setups: ["omni"], sample: id }) })).status).toBe(404);
	});

	it("need something that Coco can do", async () => {
		for (const should of ["", "other", "dance", "constructor"]) expect((await keep(should)).status).toBe(400);
	});
});

it("reads aloud only in a voice there is", async () => {
	expect((await api("/say", { method: "POST", body: JSON.stringify({ text: "Hi", voice: "nobody" }) })).status).toBe(400);
});
