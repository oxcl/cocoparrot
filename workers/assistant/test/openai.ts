import { vi } from "vitest";

const jwt = (c: object) => `x.${btoa(JSON.stringify(c))}.x`;

const sse = (events: object[]) => new Response(events.map((e) => `data: ${JSON.stringify(e)}\r\n\r\n`).join(""), { headers: { "content-type": "text/event-stream" } });
export const says = (text: string) => ({ type: "message", id: "m", role: "assistant", content: [{ type: "output_text", text }] });
export const calls = (name: string, args: object, call_id = "c1") => ({ type: "function_call", id: "f", call_id, name, arguments: JSON.stringify(args) });

/** A pretend OpenAI: the device sign-in and the text model. */
export function fakeOpenAI() {
	const seen = { refreshes: 0, asked: [] as any[], accounts: [] as (string | null)[] };
	const state = { approved: false, expiresInSec: 3600, refreshStatus: 200, status: 200, refusal: "", answers: [] as (object[] | Promise<object[]>)[] };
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
		if (url.pathname.endsWith("/codex/responses")) {
			if (state.status !== 200) return new Response(state.refusal, { status: state.status });
			seen.asked.push(JSON.parse(body));
			seen.accounts.push(headers.get("chatgpt-account-id"));
			const items = await state.answers.shift()!;
			init!.signal!.throwIfAborted();
			return sse([...items.flatMap((item: any) => [{ type: "response.output_item.added", item }, ...(item.content ?? []).map((c: any) => ({ type: "response.output_text.delta", delta: c.text })), { type: "response.output_item.done", item }]), { type: "response.completed" }]);
		}
		throw new Error(`Unexpected request to ${url}`);
	});
	return { seen, state, restore: () => spy.mockRestore() };
}
