import { env, runInDurableObject } from "cloudflare:test";
import { expect, vi } from "vitest";

const jwt = (c: object) => `x.${btoa(JSON.stringify(c))}.x`;

const sse = (events: object[]) => new Response(events.map((e) => `data: ${JSON.stringify(e)}\r\n\r\n`).join(""), { headers: { "content-type": "text/event-stream" } });
export const says = (text: string) => ({ type: "message", id: "m", role: "assistant", content: [{ type: "output_text", text }] });
export const calls = (name: string, args: object, call_id = "c1") => ({ type: "function_call", id: "f", call_id, name, arguments: JSON.stringify(args) });

/** A pretend OpenAI: the device sign-in and one voice call with its control socket. */
export function fakeOpenAI() {
	const seen = { calls: [] as { headers: Headers; body: any }[], control: [] as any[], refreshes: 0, joins: 0, recordings: [] as number[], asked: [] as any[] };
	const state = { approved: false, expiresInSec: 3600, refreshStatus: 200, callStatus: 201, refusal: "", answers: [] as (object[] | Promise<object[]>)[], heard: "What time is it?", control: undefined as WebSocket | undefined };
	/** Calls that were begun and haven't been joined yet. */
	let unjoined = 0;
	const tokens = (sec: number) =>
		Response.json({
			access_token: jwt({ exp: Math.floor(Date.now() / 1000) + sec }),
			refresh_token: `r${seen.refreshes}`,
			id_token: jwt({ "https://api.openai.com/auth": { chatgpt_account_id: "acct" } }),
		});
	const spy = vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		const url = new URL(input instanceof Request ? input.url : String(input));
		const headers = new Headers(init?.headers);
		const body = String(init?.body ?? "");
		if (url.pathname.endsWith("/deviceauth/usercode")) return Response.json({ device_auth_id: "d", user_code: "ABCD-EFGHI", interval: "5" });
		if (url.pathname.endsWith("/deviceauth/token")) return state.approved ? Response.json({ authorization_code: "c", code_verifier: "v" }) : new Response("{}", { status: 403 });
		if (url.pathname === "/oauth/token") {
			if (!body.startsWith("{")) return tokens(state.expiresInSec);
			seen.refreshes++;
			return state.refreshStatus === 200 ? tokens(3600) : new Response("{}", { status: state.refreshStatus });
		}
		if (url.pathname.endsWith("/realtime/calls")) {
			seen.calls.push({ headers, body: JSON.parse(body) });
			if (state.callStatus === 201) unjoined++;
			return new Response(state.callStatus === 201 ? "v=0 answer" : state.refusal, { status: state.callStatus, headers: { location: "/v1/realtime/calls/rtc_1" } });
		}
		if (url.pathname === "/v1/live/rtc_1") {
			if (!seen.joins++) return new Response("not yet", { status: 404 });
			const { 0: client, 1: server } = new WebSocketPair();
			server.accept();
			server.addEventListener("message", (m) => void seen.control.push(JSON.parse(String(m.data))));
			state.control = server;
			unjoined--;
			return new Response(null, { status: 101, webSocket: client });
		}
		if (url.pathname === "/backend-api/transcribe") {
			const file = (init!.body as FormData).get("file") as File;
			seen.recordings.push(file.size);
			return state.callStatus === 201 || state.callStatus === 429 ? Response.json({ text: state.heard, asset_pointer: "x" }) : new Response(state.refusal, { status: state.callStatus });
		}
		if (url.pathname.endsWith("/codex/responses")) {
			seen.asked.push(JSON.parse(body));
			const items = await state.answers.shift()!;
			init!.signal!.throwIfAborted();
			return sse([...items.flatMap((item: any) => [{ type: "response.output_item.added", item }, ...(item.content ?? []).map((c: any) => ({ type: "response.output_text.delta", delta: c.text })), { type: "response.output_item.done", item }]), { type: "response.completed" }]);
		}
		throw new Error(`Unexpected request to ${url}`);
	});
	/** The voice service tells something. The socket belongs to the user's object, so it is sent from there. */
	const emit = (e: object, user = "1") => runInDurableObject(env.ASSISTANT.getByName(user), () => state.control!.send(JSON.stringify(e)));
	/** Also a call that ended early is joined, to close it. That must not reach the next test, which would take its socket for its own. */
	const restore = async () => {
		await vi.waitFor(() => expect(unjoined).toBe(0), 5000);
		spy.mockRestore();
	};
	return { seen, state, restore, emit };
}

export const delegation = (id: string, text: string) => ({ type: "delegation.created", item: { id, type: "delegation", target: "client", content: [{ type: "input_text", text }] } });
