// Pictures and other files of MMS: from the phone that has them to everyone who can read the line, and from anywhere to the phone that sends them.
import { env, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { STORE } from "../src/attachments";
import { BASE, createAgent, device, incoming, login, phoneWithLine, upload, v1 } from "./helpers";

const PNG = [0x89, 0x50, 0x4e, 0x47];
const picture = (size: number, start = PNG) => {
	const b = new Uint8Array(size);
	for (let i = 0; i < size; i++) b[i] = (i * 31) % 251;
	b.set(start);
	return b;
};
const number = () => `555${String(Math.floor(Math.random() * 1e7)).padStart(7, "0")}`;
const wanted = async (token: string) => (await (await device(token, "/attachments")).json<{ wanted: { id: string; localId: number; n: number }[] }>()).wanted;
const bring = (token: string, id: string, file: Uint8Array<ArrayBuffer>) => device(token, `/attachments/${id}`, { method: "PUT", body: file, headers: { "content-type": "application/octet-stream" } });
const get = (auth: string, id: string) =>
	SELF.fetch(`${BASE}/api/v1/attachments/${id}`, { headers: auth.startsWith("coco_at=") ? { cookie: auth } : { authorization: `Bearer ${auth}` } });
const put = (auth: string, file: Uint8Array<ArrayBuffer>) =>
	SELF.fetch(`${BASE}/api/v1/attachments`, { method: "POST", headers: { authorization: `Bearer ${auth}`, "content-type": "image/png" }, body: file });
const messages = async (auth: string, line: number, key: string) => (await v1(auth, `/conversations/${line}/${key}`)).data;
const mms = (id: number, from: string, date: number, attachments: object[], extra: object = {}) => incoming(id, from, date, { body: "Picture\nLook", attachments, ...extra });
const data = async () => (await env.DB.prepare("SELECT COUNT(*) AS n FROM messenger_attachment_data").first<{ n: number }>())!.n;

beforeEach(async () => {
	await env.DB.batch([env.DB.prepare("DELETE FROM messenger_attachments"), env.DB.prepare("DELETE FROM messenger_attachment_data")]);
});

describe("received", () => {
	it("is asked for, brought in pieces and read back whole, by those who can read the line", async () => {
		const a = await phoneWithLine("A", 1);
		const from = number();
		await upload(a.token, [mms(-1, from, Date.now(), [{ type: "image/png", name: "x.png" }])]);
		expect((await messages(a.token, a.lineId, from)).messages[0]).toMatchObject({ body: "Picture\nLook", attachments: [{ type: "image/png", state: "waiting" }] });
		const [w] = await wanted(a.token);
		expect(w).toMatchObject({ localId: -1, n: 0 });
		expect((await get(a.token, w.id)).status).toBe(404);

		const file = picture(2_000_001);
		expect((await bring(a.token, w.id, file)).status).toBe(200);
		expect(await wanted(a.token)).toEqual([]);
		expect((await messages(a.token, a.lineId, from)).messages[0].attachments).toMatchObject([{ state: "stored", size: 2_000_001 }]);
		const cookie = await login();
		const res = await get(cookie, w.id);
		expect(res.headers.get("content-type")).toBe("image/png");
		expect(res.headers.get("cache-control")).toContain("private");
		expect(new Uint8Array(await res.arrayBuffer())).toEqual(file);

		const reader = await createAgent(cookie, [{ line: a.lineId, read: true }]);
		const other = await createAgent(cookie, [{ line: a.lineId + 1000, read: true }]);
		expect((await get(reader, w.id)).status).toBe(200);
		expect((await get(other, w.id)).status).toBe(404);
	});

	it("isn't asked for again when the phone uploads the message again, and goes with a message that isn't there any more", async () => {
		const a = await phoneWithLine("A", 1);
		const from = number();
		const t = Date.now();
		const file = [{ type: "image/jpeg" }];
		await upload(a.token, [mms(-1, from, t, file)]);
		const [w] = await wanted(a.token);
		await bring(a.token, w.id, picture(500));
		await upload(a.token, [mms(-1, from, t, file, { read: true })]);
		expect(await wanted(a.token)).toEqual([]);
		// Android gives a deleted message's id to a new one.
		await upload(a.token, [mms(-1, from, t + 5000, file)]);
		expect(await data()).toBe(0);
		expect((await wanted(a.token))[0].id).not.toBe(w.id);
	});

	it("can only be brought by its own phone", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 1);
		await upload(a.token, [mms(-1, number(), Date.now(), [{ type: "image/png" }])]);
		const [w] = await wanted(a.token);
		await bring(b.token, w.id, picture(100));
		await device(b.token, `/attachments/${w.id}`, { method: "DELETE" });
		expect(await wanted(a.token)).toHaveLength(1);
		await device(a.token, `/attachments/${w.id}`, { method: "DELETE" });
		expect(await wanted(a.token)).toEqual([]);
		expect(await data()).toBe(0);
	});

	it("is never shown as a page: only pictures open in place", async () => {
		const a = await phoneWithLine("A", 1);
		await upload(a.token, [mms(-1, number(), Date.now(), [{ type: "text/html", name: 'a".html' }, { type: "image/svg+xml" }])]);
		for (const w of await wanted(a.token)) {
			await bring(a.token, w.id, picture(50));
			const res = await get(a.token, w.id);
			expect(res.headers.get("content-type")).toBe("application/octet-stream");
			expect(res.headers.get("content-disposition")).toMatch(/^attachment; filename="[\w.-]+"$/);
			await res.arrayBuffer();
		}
	});

	it("lets the oldest go when there is no more room", async () => {
		const max = STORE.max;
		STORE.max = 1000;
		try {
			const a = await phoneWithLine("A", 1);
			const from = number();
			const t = Date.now();
			const file = [{ type: "image/png" }];
			await upload(a.token, [mms(-1, from, t - 3000, file), mms(-2, from, t - 2000, file)]);
			for (const w of await wanted(a.token)) await bring(a.token, w.id, picture(400));
			await upload(a.token, [mms(-3, from, t, file)]);
			const [w] = await wanted(a.token);
			await bring(a.token, w.id, picture(400));
			const states = (await messages(a.token, a.lineId, from)).messages.map((m: any) => m.attachments[0].state);
			expect(states).toEqual(["gone", "stored", "stored"]);
			// An older one doesn't push out a newer.
			await upload(a.token, [mms(-4, from, t - 9000, file)]);
			for (const o of await wanted(a.token)) await bring(a.token, o.id, picture(400));
			expect((await messages(a.token, a.lineId, from)).messages[0].attachments[0].state).toBe("gone");
			expect(await data()).toBe(2);
		} finally {
			STORE.max = max;
		}
	});
});

describe("sent", () => {
	it("goes to the phone of the line, and only there; its file goes once it is sent", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 1);
		const to = number();
		const file = picture(1500);
		const up = await put(b.token, file);
		expect(up.status).toBe(201);
		const { id } = await up.json<{ id: string }>();
		const sent = await v1(b.token, "/send", { method: "POST", body: { line: a.lineId, to, attachments: [id] } });
		expect(sent.status).toBe(202);
		expect((await messages(b.token, a.lineId, to)).pending).toMatchObject([{ body: "", attachments: [{ id, state: "stored" }] }]);
		const { items } = await (await device(a.token, "/outbox")).json<{ items: any[] }>();
		expect(items).toMatchObject([{ address: to, body: "", attachments: [{ id, type: "image/png" }] }]);
		expect((await device(b.token, `/attachments/${id}`)).status).toBe(404);
		expect(new Uint8Array(await (await device(a.token, `/attachments/${id}`)).arrayBuffer())).toEqual(file);
		// It can't go out a second time.
		expect((await v1(b.token, "/send", { method: "POST", body: { line: a.lineId, to, attachments: [id] } })).status).toBe(400);
		await device(a.token, `/outbox/${items[0].id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		expect(await data()).toBe(0);
	});

	it("takes pictures only, of whoever may send, and nobody else's", async () => {
		const a = await phoneWithLine("A", 1);
		const cookie = await login();
		expect((await put(a.token, picture(100, [0x3c, 0x68, 0x74, 0x6d]))).status).toBe(415);
		const reader = await createAgent(cookie, [{ line: a.lineId, read: true }]);
		expect((await put(reader, picture(100))).status).toBe(403);
		const { id } = await (await put(a.token, picture(100))).json<{ id: string }>();
		const sender = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		expect((await get(sender, id)).status).toBe(404);
		expect((await v1(sender, "/send", { method: "POST", body: { line: a.lineId, to: number(), attachments: [id] } })).status).toBe(400);
	});

	it("doesn't count as read by the phone's owner when an agent's picture goes out", async () => {
		const a = await phoneWithLine("A", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		const from = number();
		const t = Date.now();
		await upload(a.token, [incoming(1, from, t - 5000)]);
		const { id } = await (await put(agent, picture(100))).json<{ id: string }>();
		await v1(agent, "/send", { method: "POST", body: { line: a.lineId, to: from, body: "Here", attachments: [id] } });
		const { items } = await (await device(a.token, "/outbox")).json<{ items: any[] }>();
		await device(a.token, `/outbox/${items[0].id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		await upload(a.token, [mms(-7, from, t, [{ type: "image/jpeg" }], { type: 2, body: "Picture\nHere", read: true })]);
		expect((await messages(a.token, a.lineId, from)).conversation.unread).toBe(1);
	});

	it("is chosen and seen on the web", async () => {
		const a = await phoneWithLine("A", 1);
		const cookie = await login();
		const to = number();
		const form = new FormData();
		form.set("line", String(a.lineId));
		form.set("to", to);
		form.set("body", "");
		form.append("pictures", new File([picture(100)], "a.png", { type: "image/png" }));
		form.append("pictures", new File([picture(200)], "b.png", { type: "image/png" }));
		const res = await SELF.fetch(`${BASE}/send`, { method: "POST", headers: { cookie, origin: BASE }, body: form, redirect: "manual" });
		expect(res.status).toBe(302);
		const page = await (await SELF.fetch(`${BASE}/c/${a.lineId}/${to}`, { headers: { cookie } })).text();
		expect(page.match(/<img class="picture"/g)).toHaveLength(2);

		const from = `${number()}, ${number()}`;
		await upload(a.token, [mms(-1, from, Date.now(), [{ type: "image/png" }], { sender: from.split(",")[0] })]);
		const key = (await v1(cookie, "/conversations")).data.items.find((i: any) => i.address === from).addressKey;
		const group = await (await SELF.fetch(`${BASE}/c/${a.lineId}/${encodeURIComponent(key)}`, { headers: { cookie } })).text();
		expect(group).toContain("still coming from the phone");
		expect(group).toContain('name="pictures"');
	});
});
