// What people write: saved on every device, sent after a moment in which it can be taken back, never lost and never sent twice.
import { env, runDurableObjectAlarm, SELF } from "cloudflare:test";
import { FAKE_USERS, fakeAccessToken, fakeApiKey } from "@coco/auth-sdk/testing";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { encryptString } from "@coco/worker-kit";
import { sendDue, UNDO_MS } from "../src/drafts";

const BASE = "https://mail.cocoparrot.com";
const bearer = (t: string) => ({ authorization: `Bearer ${t}` });
const OWNER = bearer(fakeAccessToken(FAKE_USERS.owner));
const DOMAIN = 801, GMAIL = 802;

async function call(method: string, path: string, body?: unknown, auth: Record<string, string> = OWNER) {
	const raw = body instanceof Uint8Array;
	const res = await SELF.fetch(`${BASE}${path}`, { method, headers: { "content-type": raw ? "application/octet-stream" : "application/json", ...auth }, body: body === undefined ? undefined : raw ? body : JSON.stringify(body) });
	return { status: res.status, data: await res.json<any>() };
}
const draft = (over: object = {}) => ({ rev: 0, account: DOMAIN, from: "me@own.test", to: "Ann <ann@x.test>", cc: "", bcc: "", subject: "Hi", text: "Hello", files: [], ...over });
const stateOf = (id: string) => env.DB.prepare("SELECT state, content, error, send_at FROM mail_drafts WHERE id=?").bind(id).first<{ state: string; content: string | null; error: string | null; send_at: number }>();
/** As if the time to undo had passed. */
const passed = async () => {
	await env.DB.prepare("UPDATE mail_drafts SET send_at=1 WHERE state='queued'").run();
	await sendDue(env as any);
};
const sent = () => env.DB.prepare(`SELECT to_addr, subject, id FROM mail_messages WHERE account_id=? AND labels LIKE '%"SENT"%'`).bind(DOMAIN).all<{ to_addr: string; subject: string; id: string }>();

let out: any[] = [];
beforeAll(async () => {
	await env.DB.batch([
		env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier) VALUES (?,'own.test','-','domain','normal')").bind(DOMAIN),
		env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,history_id) VALUES (?,'me@gmail.test',?,'google','normal','1')").bind(GMAIL, await encryptString(env.TOKEN_ENC_KEY, "refresh")),
	]);
});
beforeEach(() => {
	out = [];
	(env as any).EMAIL = { send: async (m: unknown) => { out.push(m); return { messageId: `<sent-${out.length}@own.test>` }; } };
});
afterEach(async () => {
	vi.restoreAllMocks();
	await env.DB.batch([env.DB.prepare("DELETE FROM mail_drafts"), env.DB.prepare("DELETE FROM mail_messages")]);
});

describe("drafts", () => {
	it("are saved, listed on every device, counted in the sidebar and encrypted at rest", async () => {
		const id = crypto.randomUUID();
		expect(await call("PUT", `/api/drafts/${id}`, draft())).toMatchObject({ status: 200, data: { rev: 1 } });
		expect(await call("PUT", `/api/drafts/${id}`, draft({ rev: 1, text: "Hello there" }))).toMatchObject({ data: { rev: 2 } });
		expect((await call("GET", "/api/drafts")).data.items).toMatchObject([{ id, rev: 2, state: "draft", account: DOMAIN, text: "Hello there", files: [] }]);
		const views = (await call("GET", "/api/views")).data.groups.flatMap((g: any) => g.views);
		expect(views.find((v: any) => v.id === "DRAFT").unread).toBe(1);
		expect((await stateOf(id))!.content).not.toContain("Hello");
	});

	it("tell a device that it is behind instead of losing either version; a repeated request is no conflict", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		expect((await call("PUT", `/api/drafts/${id}`, draft())).data).toEqual({ rev: 1 });
		await call("PUT", `/api/drafts/${id}`, draft({ rev: 1, text: "from the phone" }));
		expect(await call("PUT", `/api/drafts/${id}`, draft({ rev: 1, text: "from the web" }))).toMatchObject({ status: 409, data: { code: "conflict" } });
		expect((await call("GET", "/api/drafts")).data.items[0].text).toBe("from the phone");
	});

	it("keep their formatting, give their images back to their writer only, and never as a page", async () => {
		const id = crypto.randomUUID(), files = [{ id: "pic", name: "p.png", type: "image/png", size: 3 }, { id: "page", name: "x.html", type: "text/html", size: 3 }];
		const marks = [{ type: "bold", start: 0, end: 2 }, { type: "image", start: 2, end: 3, file: "pic", width: 40 }];
		await call("PUT", `/api/drafts/${id}`, draft({ text: "Hi\ufffc", marks: [...marks, { type: "link", start: 0, end: 1, href: "javascript:x" }], files }));
		for (const f of files) await call("PUT", `/api/drafts/${id}/files/${f.id}`, new Uint8Array([1, 2, 3]));
		expect((await call("GET", "/api/drafts")).data.items[0].marks).toEqual(marks);
		const get = (file: string, auth = OWNER) => SELF.fetch(`${BASE}/api/drafts/${id}/files/${file}`, { headers: auth });
		const pic = await get("pic"), page = await get("page");
		expect(new Uint8Array(await pic.arrayBuffer())).toEqual(new Uint8Array([1, 2, 3]));
		expect(pic.headers.get("content-type")).toBe("image/png");
		expect(page.headers.get("content-type")).toBe("application/octet-stream");
		expect(page.headers.get("content-security-policy")).toContain("sandbox");
		await page.arrayBuffer();
		expect((await get("other")).status).toBe(404);
		expect((await get("pic", {} as any)).status).toBe(401);

		await call("POST", `/api/drafts/${id}/send`);
		await passed();
		expect(out[0]).toMatchObject({ text: "Hi[p.png]", attachments: [{ disposition: "inline", contentId: "pic@cocomail" }, { disposition: "attachment" }] });
		expect(out[0].html).toContain('<b>Hi</b><img src="cid:pic@cocomail"');
	});

	it("take their files along into the copy a device keeps for itself", async () => {
		const id = crypto.randomUUID(), copy = crypto.randomUUID(), files = [{ id: "f1", name: "a.txt", type: "text/plain", size: 1 }];
		await call("PUT", `/api/drafts/${id}`, draft());
		await call("PUT", `/api/drafts/${id}/files/f1`, new TextEncoder().encode("a"));
		await call("PUT", `/api/drafts/${copy}`, draft({ files, copyOf: id }));
		expect((await call("POST", `/api/drafts/${copy}/send`)).status).toBe(200);
	});

	it("stay discarded when a phone comes back with them", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		await call("DELETE", `/api/drafts/${id}`);
		expect((await call("PUT", `/api/drafts/${id}`, draft())).status).toBe(409);
		expect((await call("GET", "/api/drafts")).data.items).toEqual([]);
		expect(await stateOf(id)).toMatchObject({ state: "discarded", content: null });
	});

	it("are private to who writes them, and no business of API keys", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		const m = (await call("POST", "/api/members", { username: `drafter${Date.now()}`, scopes: ["send", "read"], accounts: [GMAIL] })).data;
		const member = bearer(fakeAccessToken(m.authUserId));
		expect((await call("GET", "/api/drafts", undefined, member)).data.items).toEqual([]);
		for (const [method, path] of [["PUT", ""], ["POST", "/send"], ["POST", "/cancel"]] as const) expect((await call(method, `/api/drafts/${id}${path}`, method === "PUT" ? draft({ rev: 1, account: GMAIL }) : undefined, member)).status).toBe(409);
		await call("DELETE", `/api/drafts/${id}`, undefined, member);
		expect((await stateOf(id))!.state).toBe("draft");
		// Nor may they write from, or forward out of, an account that isn't theirs.
		expect((await call("PUT", `/api/drafts/${crypto.randomUUID()}`, draft(), member)).status).toBe(403);
		const source = { account: DOMAIN, message: "x", attachment: "1" };
		expect((await call("PUT", `/api/drafts/${crypto.randomUUID()}`, draft({ account: GMAIL, files: [{ id: "f", name: "a", type: "b", size: 1, source }] }), member)).status).toBe(403);
		expect((await call("GET", "/api/drafts", undefined, bearer(fakeApiKey(FAKE_USERS.robot)))).status).toBe(403);
	});
});

describe("sending", () => {
	it("goes when the time to undo has passed, once, and leaves nothing behind", async () => {
		const id = crypto.randomUUID(), bytes = new TextEncoder().encode("a file");
		await call("PUT", `/api/drafts/${id}`, draft());
		expect((await call("PUT", `/api/drafts/${id}/files/f1`, bytes)).status).toBe(200);
		await call("PUT", `/api/drafts/${id}`, draft({ rev: 1, cc: '"Doe, Jane" <jane@x.test>', files: [{ id: "f1", name: "näme.txt", type: "text/plain", size: 6 }] }));
		const before = Date.now(), queued = await call("POST", `/api/drafts/${id}/send`);
		expect(queued.data.state).toBe("queued");
		expect(queued.data.sendAt).toBeGreaterThanOrEqual(before + UNDO_MS);
		expect((await call("POST", `/api/drafts/${id}/send`)).data).toEqual(queued.data); // asked again
		await sendDue(env as any);
		expect(out).toEqual([]); // not yet
		await env.DB.prepare("UPDATE mail_drafts SET send_at=1 WHERE id=?").bind(id).run();
		await Promise.all([sendDue(env as any), sendDue(env as any)]);
		expect(out).toHaveLength(1);
		expect(out[0]).toMatchObject({ from: "me@own.test", to: ["ann@x.test"], cc: ["jane@x.test"], subject: "Hi", attachments: [{ filename: "näme.txt", content: btoa("a file") }] });
		expect(await stateOf(id)).toMatchObject({ state: "sent", content: null });
		expect((await env.IMAGES.list({ prefix: `draft/${id}/` })).objects).toEqual([]);
		expect((await sent()).results).toMatchObject([{ to_addr: "Ann <ann@x.test>", subject: "Hi" }]);
		expect((await call("PUT", `/api/drafts/${id}`, draft())).status).toBe(409); // a late save doesn't bring it back
	});

	it("is woken by the alarm", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		await call("POST", `/api/drafts/${id}/send`);
		await env.DB.prepare("UPDATE mail_drafts SET send_at=1 WHERE id=?").bind(id).run();
		expect(await runDurableObjectAlarm(env.OUTBOX.get(env.OUTBOX.idFromName("main")))).toBe(true);
		expect((await stateOf(id))!.state).toBe("sent");
	});

	it("can be taken back until then, and not after", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		await call("POST", `/api/drafts/${id}/send`);
		expect((await call("PUT", `/api/drafts/${id}`, draft({ rev: 1, text: "late" }))).status).toBe(409);
		expect(await call("POST", `/api/drafts/${id}/cancel`)).toMatchObject({ status: 200, data: { id, state: "draft", text: "Hello" } });
		await passed();
		expect(out).toEqual([]);
		await call("POST", `/api/drafts/${id}/send`);
		await passed();
		expect((await call("POST", `/api/drafts/${id}/cancel`)).status).toBe(409);
	});

	it("says at once what is wrong", async () => {
		const attempt = async (over: object) => {
			const id = crypto.randomUUID();
			await call("PUT", `/api/drafts/${id}`, draft(over));
			const r = await call("POST", `/api/drafts/${id}/send`);
			expect((await stateOf(id))!.state).toBe("draft");
			return [r.status, r.data.error];
		};
		expect(await attempt({ to: "" })).toEqual([400, "Add someone to send it to."]);
		expect(await attempt({ to: "ann" })).toEqual([400, '"ann" is not an email address.']);
		expect(await attempt({ account: null })).toEqual([400, "Choose which address it is sent from."]);
		expect((await attempt({ files: [{ id: "nope", name: "a.pdf", type: "x", size: 1 }] }))[1]).toContain('"a.pdf" wasn\'t uploaded');
	});

	it("goes back to the drafts with the reason when it fails", async () => {
		(env as any).EMAIL = { send: async () => { throw new Error("mailbox on fire"); } };
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		await call("POST", `/api/drafts/${id}/send`);
		await passed();
		expect((await call("GET", "/api/drafts")).data.items).toMatchObject([{ id, state: "draft", error: "mailbox on fire", text: "Hello" }]);
	});

	it("doesn't guess about one that was interrupted", async () => {
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft());
		await env.DB.prepare("UPDATE mail_drafts SET state='sending', send_at=1 WHERE id=?").bind(id).run();
		await sendDue(env as any);
		expect(out).toEqual([]);
		expect(await stateOf(id)).toMatchObject({ state: "draft", error: expect.stringContaining("may have gone out") });
	});

	it("forwards the files of a mail, even when that mail is gone by then", async () => {
		const eml = ["From: a@x.test", "To: me@own.test", "Subject: S", "MIME-Version: 1.0", 'Content-Type: multipart/mixed; boundary="b"', "", "--b", "Content-Type: text/plain", "", "body", "--b", 'Content-Type: text/plain; name="note.txt"', "Content-Transfer-Encoding: base64", 'Content-Disposition: attachment; filename="note.txt"', "", btoa("noted"), "--b--", ""].join("\r\n");
		await env.IMAGES.put(`mail/${DOMAIN}/orig.eml`, eml);
		await env.DB.prepare(`INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread) VALUES (?,'orig','orig',1,'','["INBOX"]',0)`).bind(DOMAIN).run();
		const [a] = (await call("GET", `/api/messages/${DOMAIN}/orig`)).data.attachments;
		const id = crypto.randomUUID();
		await call("PUT", `/api/drafts/${id}`, draft({ files: [{ id: "f1", name: a.filename, type: a.mimeType, size: a.size, source: { account: DOMAIN, message: "orig", attachment: a.attachmentId } }] }));
		expect((await call("POST", `/api/drafts/${id}/send`)).status).toBe(200);
		await env.IMAGES.delete(`mail/${DOMAIN}/orig.eml`);
		await passed();
		expect(out[0].attachments).toMatchObject([{ filename: "note.txt", content: btoa("noted") }]);
	});
});

/** Gmail, answering what `routes` says. */
function gmail(routes: Record<string, (req: Request) => unknown>) {
	const seen: { path: string; body: any }[] = [];
	vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
		const req = input instanceof Request ? input : new Request(input as string, init), url = new URL(req.url);
		if (url.pathname.endsWith("/token")) return Response.json({ access_token: "a", expires_in: 3600 });
		const path = Object.keys(routes).find((r) => url.pathname.endsWith(r));
		if (!path) return new Response("no", { status: 404 });
		seen.push({ path, body: await req.clone().json().catch(() => null) });
		return Response.json(routes[path](req));
	});
	return seen;
}

describe("undoing a change", () => {
	const store = (labels: string[]) => env.DB.prepare("INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread) VALUES (?,'m1','m1',1,'',?,0)").bind(DOMAIN, JSON.stringify(labels)).run();
	const labels = async () => JSON.parse((await env.DB.prepare("SELECT labels FROM mail_messages WHERE account_id=? AND id='m1'").bind(DOMAIN).first<{ labels: string }>())!.labels).sort();
	it.each([
		["archived", ["INBOX"], { remove: ["INBOX"] }],
		["deleted", ["INBOX", "STARRED"], { add: ["TRASH"], remove: ["INBOX"] }],
		["deleted out of the archive", ["ARCHIVE"], { add: ["TRASH"], remove: ["INBOX"] }],
		["deleted after it was sent", ["SENT"], { add: ["TRASH"], remove: ["INBOX"] }],
		["restored", ["TRASH"], { add: ["INBOX"], remove: ["TRASH"] }],
	])("puts mail back that was %s", async (_, before, change) => {
		await store(before);
		const { undo } = (await call("POST", `/api/messages/${DOMAIN}/m1/modify`, change)).data;
		expect(await labels()).not.toEqual(before.sort());
		await call("POST", `/api/messages/${DOMAIN}/${undo.id}/modify`, undo);
		expect(await labels()).toEqual(before.sort());
	});
});

describe("conversations", () => {
	it("bring in what was never listed, oldest first, without spam, trash and drafts", async () => {
		const m = (id: string, date: number, ...labelIds: string[]) => ({ id, threadId: "t1", labelIds, internalDate: String(date), payload: { headers: [{ name: "From", value: `${id}@x.test` }] } });
		await env.DB.prepare(`INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread) VALUES (?,'b','t1',2,'','["INBOX"]',0)`).bind(GMAIL).run();
		gmail({ "/threads/t1": () => ({ messages: [m("a", 1, "SENT"), m("b", 2, "INBOX"), m("c", 3, "TRASH"), m("d", 4, "DRAFT"), m("e", 5, "INBOX")] }) });
		const ids = async (id: string) => (await call("GET", `/api/messages/${GMAIL}/${id}/thread`)).data.items.map((x: any) => x.id);
		expect(await ids("b")).toEqual(["a", "b", "e"]);
		expect(await ids("c")).toEqual(["a", "b", "c", "e"]); // the one that was opened is always there
	});

	it("show what there is when the provider doesn't answer", async () => {
		await env.DB.prepare(`INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread) VALUES (?,'b','t9',2,'','["INBOX"]',0)`).bind(GMAIL).run();
		gmail({});
		expect((await call("GET", `/api/messages/${GMAIL}/b/thread`)).data.items.map((x: any) => x.id)).toEqual(["b"]);
	});
});

describe("people", () => {
	it("suggests whom one writes to before whom one only hears from, never oneself or a machine", async () => {
		const add = (id: string, from: string, to: string, label: string) => env.DB.prepare("INSERT INTO mail_messages (account_id,id,thread_id,internal_date,snippet,labels,unread,from_addr,to_addr) VALUES (?,?,?,1,'',?,0,?,?)").bind(GMAIL, id, id, JSON.stringify([label]), from, to).run();
		await add("1", "News <news@x.test>", "me@gmail.test", "INBOX");
		await add("2", "News <news@x.test>", "me@gmail.test", "INBOX");
		await add("3", "me@gmail.test", '"Doe, Jane" <Jane@x.test>, bob@x.test', "SENT");
		await add("4", "Shop <no-reply@shop.test>", "me@gmail.test", "INBOX");
		await add("5", "Spammer <s@spam.test>", "me@gmail.test", "SPAM");
		expect((await call("GET", "/api/contacts")).data.items).toEqual([{ name: "Doe, Jane", address: "jane@x.test" }, { name: "", address: "bob@x.test" }, { name: "News", address: "news@x.test" }]);
	});
});
