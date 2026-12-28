// Outlook: an answer goes to whoever it was addressed to, says what was written, and a moved message can be moved back.
import { env } from "cloudflare:test";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import { encryptString } from "@coco/worker-kit";
import { modify, send } from "../src/providers";

const ID = 901;
beforeAll(async () => {
	const map = { fin: "INBOX", ftrash: "TRASH", farch: "ARCHIVE", fsent: "SENT" };
	await env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,folder_map) VALUES (?,'me@outlook.test',?,'microsoft','normal',?)").bind(ID, await encryptString(env.TOKEN_ENC_KEY, "refresh"), JSON.stringify(map)).run();
});
afterEach(() => vi.restoreAllMocks());

function graph(answer: (method: string, path: string, body: any) => unknown) {
	const calls: { method: string; path: string; body: any }[] = [];
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		const req = input instanceof Request ? input : new Request(input as string, init), url = new URL(req.url);
		if (url.pathname.endsWith("/token")) return Response.json({ access_token: "a", expires_in: 3600 });
		const body = await req.clone().json().catch(() => null), path = decodeURIComponent(url.pathname.replace("/v1.0/me", ""));
		calls.push({ method: req.method, path, body });
		const r = answer(req.method, path, body);
		return r instanceof Response ? r : r === undefined ? new Response(null, { status: 202 }) : Response.json(r);
	});
	return calls;
}

it("answers in the conversation, to the people and with the words that were chosen", async () => {
	const calls = graph((method, path) => (method === "GET" ? { value: [{ id: "orig" }] } : path.endsWith("/createReply") ? { id: "d1" } : undefined));
	await send(env as any, { id: ID, email: "me@outlook.test" }, { to: '"Doe, Jane" <jane@x.test>', cc: "bob@x.test", subject: "Re: S", text: "Yes", inReplyTo: "<m@x>" });
	expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual(["GET /messages", "POST /messages/orig/createReply", "PATCH /messages/d1", "POST /messages/d1/send"]);
	expect(calls[2].body).toEqual({
		subject: "Re: S", body: { contentType: "Text", content: "Yes" }, bccRecipients: [],
		toRecipients: [{ emailAddress: { name: "Doe, Jane", address: "jane@x.test" } }], ccRecipients: [{ emailAddress: { address: "bob@x.test" } }],
	});
});

it("leaves no draft behind at Outlook when it fails", async () => {
	const calls = graph((_, path) => (path.endsWith("/send") ? new Response("full", { status: 500 }) : { id: "d1" }));
	await expect(send(env as any, { id: ID, email: "me@outlook.test" }, { to: "a@x.test", subject: "S", text: "T" })).rejects.toThrow("full");
	expect(calls.at(-1)).toMatchObject({ method: "DELETE", path: "/messages/d1" });
});

it("keeps a moved message's row, under its new id, and says how to move it back", async () => {
	await env.DB.prepare(`INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread,tier) VALUES (?,'old','t',1,'','["INBOX"]',0,'urgent')`).bind(ID).run();
	graph((method, path) => (path.endsWith("/move") ? { id: "new" } : { id: "new", conversationId: "t", parentFolderId: "ftrash", isRead: true }));
	expect(await modify(env as any, ID, "old", ["TRASH"], ["INBOX"])).toEqual({ id: "new", add: ["INBOX"], remove: ["TRASH"] });
	expect((await env.DB.prepare("SELECT id, labels, tier FROM mail_messages WHERE account_id=?").bind(ID).all()).results).toEqual([{ id: "new", labels: '["TRASH"]', tier: "urgent" }]);
});
