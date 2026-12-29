import { env, SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";

// Multi-client / multi-device sync tests. D1 state is shared across tests, so every test uses fresh phones (fresh
// lines) and unique addresses; counts are checked through agents whose grants cover only the test's own lines.

import { BASE, conv, createAgent, createUser, device, incoming, installationId, login, pair, phoneWithLine, register, unique, upload, v1 } from "./helpers";

const list = async (auth: string, view = "inbox", extra = "") => (await v1(auth, `/conversations?view=${encodeURIComponent(view)}&limit=200${extra}`)).data;
const state = (auth: string, lineId: number, key: string, body: object) =>
	v1(auth, `/conversations/${lineId}/${encodeURIComponent(key)}/state`, { method: "POST", body });
const threadOf = (auth: string, lineId: number, key: string, q = "") => v1(auth, `/conversations/${lineId}/${encodeURIComponent(key)}${q}`);

async function viewsOf(auth: string) {
	const { data } = await v1(auth, "/views");
	const all = data.groups.flatMap((g: any) => g.views);
	return (id: string) => all.find((v: any) => v.id === id);
}

// ---------------------------------------------------------------------------------------------------------------------

describe("same user, several clients", () => {
	it("phone reads reach the other phone (/changes) and the web; marking unread survives phone re-uploads", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const b = await phoneWithLine("Phone B", 2);
		const cookie = await login();
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0), incoming(2, k, t0 + 1000), incoming(3, k, t0 + 2000)]);
		const c0 = (await v1(b.token, "/changes?since=0")).data.cursor;

		// Read on phone A up to the 2nd message.
		await upload(a.token, [incoming(2, k, t0 + 1000, { read: true })]);
		const ch = (await v1(b.token, `/changes?since=${c0}`)).data;
		const s = ch.states.find((x: any) => x.addressKey === k);
		expect(s).toMatchObject({ lineId: a.lineId, readUntil: t0 + 1000 });
		expect(conv(await list(cookie), k).unread).toBe(1);
		expect((await threadOf(cookie, a.lineId, k)).data.conversation.readUntil).toBe(t0 + 1000);

		// Phone A reads everything (uploading the message as read), then the web marks it unread again.
		await upload(a.token, [incoming(3, k, t0 + 2000, { read: true })]);
		expect(conv(await list(b.token), k).unread).toBe(0);
		await state(cookie, a.lineId, k, { read: false });
		expect(conv(await list(a.token), k).unread).toBe(1);

		// Phone A re-uploads its store (e.g. after an app update): old reads must not re-mark anything read.
		await upload(a.token, [incoming(1, k, t0, { read: true }), incoming(2, k, t0 + 1000, { read: true })]);
		expect(conv(await list(cookie), k).unread).toBe(1);
		// ...including the newest message, which the server already knew was read on the phone.
		await upload(a.token, [incoming(3, k, t0 + 2000, { read: true })]);
		expect(conv(await list(cookie), k).unread).toBe(1);
	});

	it("re-uploading an old sent message doesn't undo 'mark unread'", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0), { localId: 2, subId: 1, address: k, body: "reply", type: 2, date: t0 + 1000, read: true }]);
		expect(conv(await list(a.token), k).unread).toBe(0);
		await state(a.token, a.lineId, k, { read: false });
		expect(conv(await list(a.token), k).unread).toBe(1);
		await upload(a.token, [{ localId: 2, subId: 1, address: k, body: "reply", type: 2, date: t0 + 1000, read: true }]);
		expect(conv(await list(a.token), k).unread).toBe(1);
	});

	it("a message received just before 'read' but uploaded after it stays unread", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0)]);
		await state(cookie, a.lineId, k, { read: true });
		// The phone received this a moment before the web read the conversation, but its upload was slow.
		await upload(a.token, [incoming(2, k, Date.now() - 2000)]);
		expect(conv(await list(cookie), k).unread).toBe(1);
	});

	it("a message received just before 'archive' but uploaded after it brings the conversation back", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0)]);
		await state(a.token, a.lineId, k, { archived: true });
		expect(conv(await list(a.token, "inbox"), k)).toBeUndefined();
		await upload(a.token, [incoming(2, k, Date.now() - 2000)]);
		expect(conv(await list(a.token, "inbox"), k)).toBeTruthy();
	});

	it("concurrent state changes from two clients of the same user don't overwrite each other", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		for (let i = 0; i < 5; i++) {
			const k = unique();
			await upload(a.token, [incoming(i + 1, k, Date.now() - 60_000)]);
			await Promise.all([
				state(a.token, a.lineId, k, { pinned: true }),
				state(cookie, a.lineId, k, { starred: true }),
				state(cookie, a.lineId, k, { read: true }),
			]);
			const t = (await threadOf(cookie, a.lineId, k)).data.conversation;
			expect({ pinned: t.pinned, starred: t.starred, unread: t.unread }).toEqual({ pinned: true, starred: true, unread: 0 });
		}
	});

	it("the state response reports the real archive state", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		await state(a.token, a.lineId, k, { archived: true });
		await upload(a.token, [incoming(2, k, Date.now())]);
		// Starring it now must not claim it is still archived: the new message brought it back.
		const r = await state(a.token, a.lineId, k, { starred: true });
		expect(r.data.archived).toBe(false);
		expect((await threadOf(a.token, a.lineId, k)).data.conversation.archived).toBe(false);
	});
});

describe("feeds of different users", () => {
	it("owner, member and agent keep separate read/star/archive/pin/drafts in every view, and counts match lists", async () => {
		const a = await phoneWithLine("Shared", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		const member = await createUser(cookie, "member", [{ line: a.lineId, read: true }]);
		const memberAuth = (await v1(cookie, "/keys", { method: "POST", body: { name: "m", userId: member.id } })).data.key;
		const ks = [unique(), unique(), unique(), unique(), unique(), unique()];
		const t0 = Date.now() - 600_000;
		await upload(
			a.token,
			ks.map((k, i) => incoming(i + 1, k, t0 + i * 1000)),
		);
		await upload(a.token, [{ localId: 100, subId: 1, address: ks[5], body: "my reply", type: 2, date: t0 + 9000, read: true }]);
		// ks[5] was answered on the phone: read for the owner only.

		// The agent acts on its own feed.
		await state(agent, a.lineId, ks[0], { starred: true });
		await state(agent, a.lineId, ks[1], { archived: true });
		await state(agent, a.lineId, ks[2], { pinned: true });
		await v1(agent, "/drafts", { method: "PUT", body: { line: a.lineId, to: ks[3], body: "agent draft" } });
		await state(agent, a.lineId, ks[4], { read: true });
		// The member acts differently.
		await state(memberAuth, a.lineId, ks[1], { starred: true, read: true });

		const views = ["inbox", "starred", "all", "archive", `line:${a.lineId}`, "sent", "drafts", "spam", "trash"];
		for (const who of [cookie, a.token]) {
			// The owner sees none of the agent's or member's state.
			for (const v of views) {
				for (const item of (await list(who, v)).items.filter((i: any) => ks.includes(i.addressKey))) {
					expect(item.starred, `${v} ${item.addressKey}`).toBe(false);
					expect(item.pinned).toBe(false);
					expect(item.archived).toBe(false);
					if (v !== "drafts") expect(item.draft).toBe(null);
				}
			}
			const inbox = await list(who, "inbox");
			for (const k of ks.slice(0, 5)) expect(conv(inbox, k)?.unread, k).toBe(1);
			expect(conv(inbox, ks[5]).unread).toBe(0);
			expect(conv(await list(who, "drafts"), ks[3])).toBeUndefined();
		}

		// The agent's own feed.
		expect(conv(await list(agent, "starred"), ks[0])).toBeTruthy();
		expect(conv(await list(agent, "inbox"), ks[1])).toBeUndefined();
		expect(conv(await list(agent, "archive"), ks[1])).toBeTruthy();
		expect((await list(agent, "inbox")).items[0].addressKey).toBe(ks[2]);
		expect(conv(await list(agent, "drafts"), ks[3]).draft).toBe("agent draft");
		expect(conv(await list(agent, "inbox"), ks[3]).draft).toBe("agent draft");
		expect(conv(await list(agent, "inbox"), ks[4]).unread).toBe(0);
		expect(conv(await list(agent, "inbox"), ks[5]).unread).toBe(1); // the owner's reply doesn't read it for the agent
		// The member's own feed.
		expect(conv(await list(memberAuth, "starred"), ks[1])).toBeTruthy();
		expect(conv(await list(memberAuth, "starred"), ks[0])).toBeUndefined();
		expect(conv(await list(memberAuth, "inbox"), ks[1]).unread).toBe(0);
		expect(conv(await list(memberAuth, "inbox"), ks[4]).unread).toBe(1);

		// Counts match list contents (these users only see this test's line).
		for (const who of [agent, memberAuth]) {
			const v = await viewsOf(who);
			const unreadIn = async (view: string) => (await list(who, view)).items.filter((i: any) => i.unread > 0).length;
			expect(v("inbox").unread).toBe(await unreadIn("inbox"));
			expect(v("starred").unread).toBe(await unreadIn("starred"));
			expect(v(`line:${a.lineId}`).unread).toBe(await unreadIn(`line:${a.lineId}`));
			expect(v("drafts").count).toBe((await list(who, "drafts")).items.length);
		}
	});

	it("an agent's own sends don't read the conversation for the owner (outbox round trip)", async () => {
		const a = await phoneWithLine("Phone", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0)]);
		const sent = await v1(agent, "/send", { method: "POST", body: { line: a.lineId, to: k, body: "agent reply" } });
		expect(sent.status).toBe(202);
		expect(conv(await list(agent), k).unread).toBe(0);
		const claim = (await (await device(a.token, "/outbox")).json<{ items: any[] }>()).items;
		expect(claim.map((i) => i.id)).toContain(sent.data.id);
		await device(a.token, `/outbox/${sent.data.id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		// The phone uploads the SMS it sent for the agent.
		await upload(a.token, [{ localId: 2, subId: 1, address: k, body: "agent reply", type: 2, date: Date.now(), read: true }]);
		expect(conv(await list(cookie), k).unread).toBe(1);
		expect(conv(await list(agent), k).unread).toBe(0);
	});

	it("feed 'new' vs 'all', and messages dated in the future", async () => {
		const a = await phoneWithLine("Phone", 1);
		const cookie = await login();
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 3_600_000)]);
		const fresh = await createAgent(cookie, [{ line: a.lineId, read: true }], "new");
		const all = await createAgent(cookie, [{ line: a.lineId, read: true }], "all");
		expect(conv(await list(fresh), k).unread).toBe(0);
		expect(conv(await list(all), k).unread).toBe(1);
		// "mark unread" works below the feed start too.
		await state(fresh, a.lineId, k, { read: false });
		expect(conv(await list(fresh), k).unread).toBe(1);

		// A phone whose clock runs ahead: reading still covers the "future" message.
		const k2 = unique();
		await upload(a.token, [incoming(2, k2, Date.now() + 3_600_000)]);
		expect(conv(await list(fresh), k2).unread).toBe(1);
		await state(fresh, a.lineId, k2, { read: true });
		expect(conv(await list(fresh), k2).unread).toBe(0);
		expect(conv(await list(all), k2).unread).toBe(1);
		await state(fresh, a.lineId, k2, { archived: true });
		expect(conv(await list(fresh, "archive"), k2)).toBeTruthy();
	});
});

describe("uploads", () => {
	it("is idempotent under duplicate, concurrent and out-of-order uploads", async () => {
		const a = await phoneWithLine("Phone", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		const batch = [1, 2, 3, 4, 5].map((i) => incoming(i, k, t0 + i * 1000));
		const results = await Promise.all([upload(a.token, batch), upload(a.token, batch), upload(a.token, [...batch].reverse())]);
		expect(results.map((r) => r.accepted)).toEqual([5, 5, 5]);
		const t = (await threadOf(a.token, a.lineId, k)).data;
		expect(t.messages.map((m: any) => m.body)).toEqual(["in 1", "in 2", "in 3", "in 4", "in 5"]);
		expect(t.conversation.unread).toBe(5);
		// An older message arriving late doesn't change the snippet.
		await upload(a.token, [incoming(6, k, t0 - 5000)]);
		const item = conv(await list(a.token), k);
		expect(item).toMatchObject({ snippet: "in 5", unread: 6 });
	});

	it("a list says whether the last message went out", async () => {
		const a = await phoneWithLine("Phone", 1);
		const cookie = await login();
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0)]);
		expect(conv(await list(a.token), k).status).toBe("received");
		const row = async () => (await (await SELF.fetch(`https://sms.test/v/inbox`, { headers: { cookie } })).text()).split('<a class="row').find((r) => r.includes(`reply ${k}`))!;
		for (const [type, status, label] of [[4, "sending", "Sending"], [5, "failed", "Not sent"], [2, "sent", "Sent"]] as const) {
			await upload(a.token, [{ localId: 2, subId: 1, address: k, body: `reply ${k}`, type, date: t0 + 1000, read: true }]);
			expect(conv(await list(a.token), k)).toMatchObject({ status, fromMe: true });
			expect(await row()).toContain(`aria-label="${label}"`);
		}
	});

	it("keeps cloud spam/trash when the phone re-uploads the messages", async () => {
		const a = await phoneWithLine("Phone", 1);
		const k1 = unique();
		const k2 = unique();
		const k3 = unique();
		const t0 = Date.now() - 60_000;
		const msgs = [incoming(1, k1, t0), incoming(2, k2, t0), incoming(3, k3, t0), incoming(4, k3, t0 + 1)];
		await upload(a.token, msgs);
		await v1(a.token, `/conversations/${a.lineId}/${k1}/trash`, { method: "POST", body: { trashed: true } });
		await v1(a.token, `/conversations/${a.lineId}/${k2}/spam`, { method: "POST", body: { spam: true } });
		const { data: t3 } = await threadOf(a.token, a.lineId, k3);
		await v1(a.token, "/messages/action", { method: "POST", body: { ids: [t3.messages[1].id], action: "trash" } });
		await upload(a.token, msgs);
		const inbox = await list(a.token, "inbox");
		expect(conv(inbox, k1)).toBeUndefined();
		expect(conv(inbox, k2)).toBeUndefined();
		expect(conv(inbox, k3).snippet).toBe("in 3");
		expect(conv(await list(a.token, "trash"), k1)).toBeTruthy();
		expect(conv(await list(a.token, "spam"), k2)).toBeTruthy();
	});

	it("deletes what has been in the trash for 30 days, with its files, and nothing else", async () => {
		const a = await phoneWithLine("Phone", 1);
		const [old, recent, kept] = [unique(), unique(), unique()];
		const t0 = Date.now() - 90 * 24 * 3600_000;
		await upload(a.token, [incoming(1, old, t0), incoming(2, recent, t0), incoming(3, kept, t0)]);
		for (const k of [old, recent]) await v1(a.token, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
		const age = (days: number, k: string) =>
			env.DB.prepare("UPDATE messenger_messages SET updated_at = ? WHERE line_id = ? AND address_key = ?").bind(Date.now() - days * 24 * 3600_000, a.lineId, k).run();
		await Promise.all([age(31, old), age(29, recent), age(90, kept)]);
		const { device_id } = (await env.DB.prepare("SELECT device_id FROM messenger_messages WHERE address_key = ?").bind(old).first<{ device_id: string }>())!;
		const file = crypto.randomUUID();
		await env.DB.batch([
			env.DB.prepare("INSERT INTO messenger_attachments (id, device_id, local_id, type, state, date) VALUES (?, ?, 1, 'image/png', 'stored', 0)").bind(file, device_id),
			env.DB.prepare("INSERT INTO messenger_attachment_data (id, n, data) VALUES (?, 0, '')").bind(file),
		]);
		const trash = await list(a.token, "trash");
		expect(conv(trash, old)).toBeUndefined();
		expect(conv(trash, recent)).toBeTruthy();
		expect(conv(await list(a.token, "all"), kept)).toBeTruthy();
		const left = await env.DB.prepare("SELECT (SELECT COUNT(*) FROM messenger_messages WHERE address_key = ?) + (SELECT COUNT(*) FROM messenger_attachments WHERE id = ?) + (SELECT COUNT(*) FROM messenger_attachment_data WHERE id = ?) AS n").bind(old, file, file).first<{ n: number }>();
		expect(left!.n).toBe(0);
	});

	it("moves only what was there when a phone that was offline deleted or reported it", async () => {
		const a = await phoneWithLine("Phone", 1);
		const k1 = unique();
		const k2 = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k1, t0), incoming(2, k1, t0 + 10), incoming(3, k2, t0), incoming(4, k2, t0 + 10)]);
		await v1(a.token, `/conversations/${a.lineId}/${k1}/trash`, { method: "POST", body: { trashed: true, until: t0 } });
		await v1(a.token, `/conversations/${a.lineId}/${k2}/spam`, { method: "POST", body: { spam: true, until: t0 } });
		const inbox = await list(a.token, "inbox");
		expect(conv(inbox, k1)).toMatchObject({ snippet: "in 2", unread: 1 });
		expect(conv(inbox, k2)).toMatchObject({ snippet: "in 4", unread: 1 });
		expect(conv(await list(a.token, "trash"), k1).snippet).toBe("in 1");
		expect(conv(await list(a.token, "spam"), k2).snippet).toBe("in 3");
	});
});

describe("lines", () => {
	it("moves pre-SIM history onto SIMs with per-user state, and keeps removed SIMs readable", async () => {
		const token = await pair("Pre-SIM phone");
		const cookie = await login();
		const k1 = unique();
		const k2 = unique();
		const t0 = Date.now() - 60_000;
		// Before the phone knew its SIMs.
		await upload(token, [
			{ localId: 1, address: k1, body: "sim1 msg", type: 1, date: t0, read: false },
			{ localId: 2, address: k2, body: "sim2 msg", type: 1, date: t0 + 1, read: false },
		]);
		const oldLine = conv(await list(token, "all"), k1).lineId;
		const agent = await createAgent(cookie, [{ line: 0, read: true }]);
		await state(token, oldLine, k2, { pinned: true });
		await state(agent, oldLine, k2, { starred: true, read: true });

		// The phone learns it has two SIMs and re-uploads with subIds.
		const r = await device(token, "/lines", {
			method: "POST",
			body: JSON.stringify({ lines: [{ subId: 11, slot: 0 }, { subId: 12, slot: 1 }] }),
		});
		const { lines } = await r.json<{ lines: { id: number; subId: number }[] }>();
		const sim1 = lines.find((l) => l.subId === 11)!.id;
		const sim2 = lines.find((l) => l.subId === 12)!.id;
		expect(sim1).toBe(oldLine);
		await upload(token, [
			{ localId: 1, subId: 11, address: k1, body: "sim1 msg", type: 1, date: t0, read: false },
			{ localId: 2, subId: 12, address: k2, body: "sim2 msg", type: 1, date: t0 + 1, read: false },
		]);
		const moved = conv(await list(token, "inbox"), k2);
		expect(moved).toMatchObject({ lineId: sim2, pinned: true, unread: 1 });
		expect(conv(await list(agent, "inbox"), k2)).toMatchObject({ lineId: sim2, starred: true, pinned: false, unread: 0 });
		expect(conv(await list(token, `line:${sim1}`), k2)).toBeUndefined();

		// SIM 2 is taken out: its line leaves the sidebar, but its history stays readable.
		await device(token, "/lines", { method: "POST", body: JSON.stringify({ lines: [{ subId: 11, slot: 0 }] }) });
		const v = await viewsOf(token);
		expect(v(`line:${sim2}`)).toBeUndefined();
		expect(conv(await list(token, "inbox"), k2)).toBeTruthy();
		const t = await threadOf(token, sim2, k2);
		expect(t.status).toBe(200);
		expect(t.data.messages.map((m: any) => m.body)).toEqual(["sim2 msg"]);
		expect(t.data.conversation.canSend).toBe(false);
		expect((await state(agent, sim2, k2, { read: false })).status).toBe(200);
	});

	it("leaves out drafts another SMS app left on the phone", async () => {
		const a = await phoneWithLine("Phone", 1);
		await upload(a.token, [{ localId: 1, subId: 1, address: "", body: "I forgot my", type: 3, date: Date.now(), read: true }]);
		expect((await list(a.token, "all")).items.filter((i: any) => i.addressKey === "")).toEqual([]);
	});

	it("files messages from an unknown SIM on a hidden line that is still readable", async () => {
		const a = await phoneWithLine("Phone", 1);
		const k = unique();
		await upload(a.token, [{ localId: 1, subId: 77, address: k, body: "old sim", type: 1, date: Date.now() - 60_000 }]);
		const item = conv(await list(a.token, "all"), k);
		expect(item.lineId).not.toBe(a.lineId);
		expect((await threadOf(a.token, item.lineId, k)).status).toBe(200);
	});
});

describe("outbox", () => {
	it("hands each item to the phone that owns its line, exactly once, even when phones poll concurrently", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 2);
		const cookie = await login();
		const ids: Record<string, number> = {};
		for (let i = 0; i < 6; i++) {
			const line = i % 2 ? b.lineId : a.lineId;
			const r = await v1(cookie, "/send", { method: "POST", body: { line, to: unique(), body: `m${i}` } });
			ids[r.data.id] = line;
		}
		const claims = await Promise.all([a, b, a, b].map(async (p) => ({ p, items: (await (await device(p.token, "/outbox")).json<{ items: any[] }>()).items })));
		const seen = new Set<string>();
		for (const { p, items } of claims) {
			for (const item of items) {
				if (!(item.id in ids)) continue; // other tests' items
				expect(seen.has(item.id)).toBe(false);
				seen.add(item.id);
				expect(item.lineId).toBe(p.lineId);
				expect(ids[item.id]).toBe(p.lineId);
			}
		}
		expect(seen.size).toBe(6);
	});

	it("reports failures, and only the claiming phone can report", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 2);
		const cookie = await login();
		const k = unique();
		const r = await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to: k, body: "will fail" } });
		await device(a.token, "/outbox");
		// Phone B can't touch phone A's item.
		await device(b.token, `/outbox/${r.data.id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		expect((await v1(cookie, `/outbox/${r.data.id}`)).data.status).toBe("sending");
		await device(a.token, `/outbox/${r.data.id}`, { method: "POST", body: JSON.stringify({ status: "failed", error: "no signal" }) });
		expect((await v1(cookie, `/outbox/${r.data.id}`)).data).toMatchObject({ status: "failed", error: "no signal" });
		expect((await threadOf(cookie, a.lineId, k)).data.pending).toEqual([expect.objectContaining({ status: "failed", error: "no signal" })]);
		// Visibility: users who can read the line see it; others get 404.
		const reader = await createAgent(cookie, [{ line: a.lineId, read: true }]);
		const outsider = await createAgent(cookie, [{ line: b.lineId, read: true }]);
		expect((await v1(reader, `/outbox/${r.data.id}`)).status).toBe(200);
		expect((await v1(outsider, `/outbox/${r.data.id}`)).status).toBe(404);
	});
});

describe("permissions", () => {
	it("a user without grants sees nothing, and unreadable lines look exactly like missing ones", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 2);
		const cookie = await login();
		const ka = unique();
		const kb = unique();
		await upload(a.token, [incoming(1, ka, Date.now() - 60_000)]);
		await upload(b.token, [incoming(1, kb, Date.now() - 60_000, { subId: 2 })]);
		const none = await createAgent(cookie, []);
		expect((await v1(none, "/lines")).data.lines).toEqual([]);
		expect((await list(none, "all")).items).toEqual([]);
		expect((await viewsOf(none))("inbox").unread).toBe(0);
		expect((await v1(none, `/conversations?view=line:${a.lineId}`)).status).toBe(404);
		expect((await threadOf(none, a.lineId, ka)).status).toBe(404);
		expect((await state(none, a.lineId, ka, { read: true })).status).toBe(404);
		expect((await v1(none, "/drafts", { method: "PUT", body: { line: a.lineId, to: ka, body: "x" } })).status).toBe(404);
		expect((await v1(none, "/send", { method: "POST", body: { line: a.lineId, to: ka, body: "x" } })).status).toBe(404);
		expect((await v1(none, `/conversations/${a.lineId}/${ka}/trash`, { method: "POST", body: { trashed: true } })).status).toBe(404);

		// An agent that can read and organize line A only.
		const one = await createAgent(cookie, [{ line: a.lineId, read: true, organize: true }]);
		const { data: tb } = await threadOf(a.token, b.lineId, kb);
		const onB = await v1(one, "/messages/action", { method: "POST", body: { ids: [tb.messages[0].id], action: "trash" } });
		const missing = await v1(one, "/messages/action", { method: "POST", body: { ids: [`${crypto.randomUUID()}:1`], action: "trash" } });
		expect({ status: onB.status, data: onB.data }).toEqual({ status: missing.status, data: missing.data });
		expect((await threadOf(a.token, b.lineId, kb)).data.messages[0].trashed).toBe(false);
		expect((await v1(one, `/conversations/${b.lineId}/${kb}/spam`, { method: "POST", body: { spam: true } })).status).toBe(404);
		expect((await v1(one, `/conversations/${a.lineId}/${ka}/spam`, { method: "POST", body: { spam: true } })).status).toBe(200);
		const flagged = (await v1(one, "/changes?since=0")).data.messages;
		expect(flagged.every((m: any) => m.lineId === a.lineId)).toBe(true);
	});

	it("disabling a user stops its sessions, keys and phones; re-enabling doesn't revive keys", async () => {
		const cookie = await login();
		const m = await createUser(cookie, "member", []);
		const session = await login(m.username);
		const phone = await phoneWithLine("Member phone", 3, m.username);
		const key = (await v1(session, "/keys", { method: "POST", body: { name: "cli" } })).data.key;
		for (const auth of [session, phone.token, key]) expect((await v1(auth, "/me")).status).toBe(200);
		await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { disabled: true } });
		for (const auth of [session, phone.token, key]) expect((await v1(auth, "/me")).status).toBe(401);
		expect((await device(phone.token, "/outbox")).status).toBe(401);
		expect((await SELF.fetch(`${BASE}/v/inbox`, { headers: { cookie: session }, redirect: "manual" })).status).toBe(302);
		await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { disabled: false } });
		expect((await v1(key, "/me")).status).toBe(401);
	});

	it("members keep full access to their own phones' lines when the owner edits their grants", async () => {
		const owner = await phoneWithLine("Owner phone", 1);
		const cookie = await login();
		const m = await createUser(cookie, "member", []);
		const own = await phoneWithLine("Member phone", 5, m.username);
		const k = unique();
		await upload(own.token, [incoming(1, k, Date.now() - 60_000, { subId: 5 })]);
		// The member can't see the owner's line.
		expect((await v1(own.token, "/me")).data.lines.map((l: any) => l.id)).toEqual([own.lineId]);
		await v1(cookie, `/users/${m.id}`, { method: "PATCH", body: { grants: [{ line: owner.lineId, read: true }] } });
		const me = (await v1(own.token, "/me")).data;
		expect(me.lines.find((l: any) => l.id === own.lineId)).toMatchObject({ read: true, send: true, organize: true });
		expect(me.lines.find((l: any) => l.id === owner.lineId)).toMatchObject({ read: true, send: false });
		expect(conv(await list(own.token), k)).toBeTruthy();
	});

	it("agents can't pair phones or sign in with a password", async () => {
		const cookie = await login();
		const u = await createUser(cookie, "agent", []);
		expect((await v1(u.key, `/users/${u.id}`, { method: "PATCH", body: { password: "agent-pass-1" } })).status).not.toBe(500);
		const res = await register(u.key, { installationId: installationId(), name: "Agent phone" });
		expect(res.status).toBe(403);
		const web = await SELF.fetch(`${BASE}/login`, {
			method: "POST",
			headers: { origin: BASE, "content-type": "application/x-www-form-urlencoded" },
			body: `username=${u.username}&password=agent-pass-1`,
			redirect: "manual",
		});
		expect(web.status).toBe(401);
	});

	it("cookie writes must be JSON (or same-origin); bearer writes needn't be", async () => {
		const cookie = await login();
		const a = await phoneWithLine("A", 1);
		const k = unique();
		const put = await SELF.fetch(`${BASE}/api/v1/drafts`, {
			method: "PUT",
			headers: { cookie, "content-type": "text/plain" },
			body: JSON.stringify({ line: a.lineId, to: k, body: "x" }),
		});
		expect(put.status).toBe(403);
		expect(await put.json()).toMatchObject({ error: "csrf_rejected" });
		const form = await SELF.fetch(`${BASE}/api/v1/conversations/${a.lineId}/${k}/state`, {
			method: "POST",
			headers: { cookie, "content-type": "application/x-www-form-urlencoded", origin: "https://evil.example" },
			body: "read=true",
		});
		expect(form.status).toBe(403);
		const bearer = await SELF.fetch(`${BASE}/api/v1/drafts`, {
			method: "PUT",
			headers: { authorization: `Bearer ${a.token}`, "content-type": "text/plain", origin: "https://evil.example" },
			body: JSON.stringify({ line: a.lineId, to: k, body: "x" }),
		});
		expect(bearer.status).toBe(200);
	});
});

describe("listing", () => {
	async function pages(auth: string, view: string, limit: number, extra = "") {
		const seen: string[] = [];
		let before = "";
		for (let i = 0; i < 50; i++) {
			const { data } = await v1(auth, `/conversations?view=${view}&limit=${limit}${before}${extra}`);
			seen.push(...data.items.map((x: any) => x.id));
			if (!data.hasMore) return seen;
			before = `&before=${data.next}`;
		}
		throw new Error("too many pages");
	}

	it("pages through conversations with pins and equal dates without duplicates or gaps", async () => {
		const a = await phoneWithLine("Pager", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true }]);
		const ks = Array.from({ length: 12 }, () => unique());
		const t0 = Date.now() - 600_000;
		// Groups of conversations share the same last date (e.g. restored backups with second precision).
		await upload(
			a.token,
			ks.map((k, i) => incoming(i + 1, k, t0 + Math.floor(i / 4) * 1000)),
		);
		for (const k of ks.slice(0, 5)) await state(agent, a.lineId, k, { pinned: true });
		await state(agent, a.lineId, ks[11], { archived: true });
		for (const [view, expected] of [
			["inbox", 11],
			[`line:${a.lineId}`, 12],
			["all", 12],
		] as const) {
			for (const limit of [1, 2, 3, 5]) {
				const ids = await pages(agent, view, limit);
				expect(new Set(ids).size, `${view} limit ${limit}`).toBe(ids.length);
				expect(ids.length, `${view} limit ${limit}`).toBe(expected);
			}
		}
		// Pinned first, on the first page, even if there are more pins than the limit.
		const first = (await v1(agent, `/conversations?view=inbox&limit=2`)).data;
		expect(first.items.filter((i: any) => i.pinned)).toHaveLength(5);
	});

	it("pages backwards through a thread with equal message dates", async () => {
		const a = await phoneWithLine("Pager", 1);
		const k = unique();
		const t0 = Date.now() - 600_000;
		await upload(
			a.token,
			Array.from({ length: 9 }, (_, i) => incoming(i + 1, k, t0 + Math.floor(i / 3) * 1000)),
		);
		const seen: string[] = [];
		let before = "";
		for (let i = 0; i < 20; i++) {
			const { data } = await threadOf(a.token, a.lineId, k, `?limit=2${before}`);
			seen.unshift(...data.messages.map((m: any) => m.body));
			if (!data.hasMore) break;
			before = `&before=${data.messages[0].date}`;
		}
		expect(new Set(seen).size).toBe(9);
		expect(seen).toHaveLength(9);
	});

	it("search finds conversations by body and address, escapes LIKE, and doesn't change archive state", async () => {
		const a = await phoneWithLine("Search", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true }]);
		const k = unique();
		const k2 = unique();
		const t0 = Date.now() - 600_000;
		await upload(a.token, [
			{ ...incoming(1, k, t0), body: "100% sure_thing" },
			{ ...incoming(2, k2, t0), body: "100 percent sureXthing" },
		]);
		expect((await list(agent, "all", "&q=" + encodeURIComponent("%"))).items.map((i: any) => i.addressKey)).toEqual([k]);
		expect((await list(agent, "all", "&q=" + encodeURIComponent("e_t"))).items.map((i: any) => i.addressKey)).toEqual([k]);
		expect((await list(agent, "all", "&q=" + k2)).items.map((i: any) => i.addressKey)).toEqual([k2]);

		// Archived, then a new message brings it back: a search hitting only the old message must agree.
		await state(agent, a.lineId, k, { archived: true });
		await upload(a.token, [{ ...incoming(3, k, t0 + 5000), body: "brand new" }]);
		const hit = conv(await list(agent, "inbox", "&q=sure_thing"), k);
		expect(hit).toBeTruthy();
		expect(hit.archived).toBe(false);
		expect(conv(await list(agent, "archive", "&q=sure_thing"), k)).toBeUndefined();
	});

	it("the sent view reports the archive state like the other views", async () => {
		const a = await phoneWithLine("Sent", 1);
		const agent = await createAgent(await login(), [{ line: a.lineId, read: true }]);
		const k = unique();
		const t0 = Date.now() - 600_000;
		await upload(a.token, [incoming(1, k, t0), { localId: 2, subId: 1, address: k, body: "out", type: 2, date: t0 + 1000, read: true }]);
		await state(agent, a.lineId, k, { archived: true });
		expect(conv(await list(agent, "sent"), k).archived).toBe(true);
		await upload(a.token, [incoming(3, k, t0 + 2000)]);
		expect(conv(await list(agent, "inbox"), k).archived).toBe(false);
		expect(conv(await list(agent, "sent"), k).archived).toBe(false);
	});
});

describe("changes feed", () => {
	it("reports restores and unspams, not only new flags", async () => {
		const a = await phoneWithLine("A", 1);
		const b = await phoneWithLine("B", 2);
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		const c0 = (await v1(b.token, "/changes?since=0")).data.cursor;
		await v1(b.token, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
		const c1 = (await v1(b.token, `/changes?since=${c0}`)).data;
		expect(c1.messages.find((m: any) => m.addressKey === k)).toMatchObject({ trashed: true });
		await v1(b.token, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: false } });
		const c2 = (await v1(b.token, `/changes?since=${c1.cursor}`)).data;
		expect(c2.messages.find((m: any) => m.addressKey === k)).toMatchObject({ trashed: false, spam: false });
		expect(conv(await list(b.token, "inbox"), k)).toBeTruthy();
		await v1(b.token, `/conversations/${a.lineId}/${k}/spam`, { method: "POST", body: { spam: true } });
		await v1(b.token, `/conversations/${a.lineId}/${k}/spam`, { method: "POST", body: { spam: false } });
		const c3 = (await v1(b.token, `/changes?since=${c2.cursor}`)).data;
		expect(c3.messages.find((m: any) => m.addressKey === k)).toMatchObject({ trashed: false, spam: false });
		expect(conv(await list(b.token, "inbox"), k)).toBeTruthy();
	});

	it("doesn't lose a write that commits after a poll it raced with", async () => {
		const a = await phoneWithLine("A", 1);
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		const before = Date.now();
		const r = (await v1(a.token, "/changes?since=0")).data;
		// A state write that took its timestamp before the poll read, but committed after it (another isolate).
		await env.DB.prepare("INSERT INTO messenger_conv_state (user_id, line_id, address_key, read_until, starred, updated_at) VALUES (1, ?, ?, 0, 1, ?)")
			.bind(a.lineId, k, before - 1)
			.run();
		const next = (await v1(a.token, `/changes?since=${r.cursor}`)).data;
		expect(next.states.find((s: any) => s.addressKey === k)).toMatchObject({ starred: true });
	});

	it("pages through more than 1000 changes with the same timestamp", async () => {
		const a = await phoneWithLine("Bulk", 1);
		const b = await phoneWithLine("Other", 2);
		const k = unique();
		const t0 = Date.now() - 3_600_000;
		for (let start = 0; start < 1200; start += 500) {
			await upload(
				a.token,
				Array.from({ length: Math.min(500, 1200 - start) }, (_, i) => incoming(start + i + 1, k, t0 + start + i, { read: true })),
			);
		}
		const c0 = (await v1(b.token, "/changes?since=0")).data.cursor;
		// Trashing the whole conversation flags 1200 messages in one write: a phone polling right away gets them all.
		await v1(b.token, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
		const ids = new Set<string>();
		let since = c0;
		for (let i = 0; i < 3; i++) {
			const res = (await v1(b.token, `/changes?since=${since}`)).data;
			for (const m of res.messages) if (m.addressKey === k && m.trashed) ids.add(m.id);
			expect(res.cursor).toBeGreaterThanOrEqual(since);
			since = res.cursor;
		}
		expect(ids.size).toBe(1200);

		// The same bulk write seen later (outside the lag window): one page with all of it, then the cursor moves past it.
		const old = Date.now() - 60_000;
		await env.DB.prepare("UPDATE messenger_messages SET updated_at = ? WHERE line_id = ? AND address_key = ?").bind(old, a.lineId, k).run();
		const first = (await v1(b.token, `/changes?since=${old - 1}`)).data;
		expect(first.messages.filter((m: any) => m.addressKey === k)).toHaveLength(1200);
		expect(first.cursor).toBe(old);
		const second = (await v1(b.token, `/changes?since=${first.cursor}`)).data;
		expect(second.messages.filter((m: any) => m.addressKey === k)).toHaveLength(0);
	}, 60_000);
});

describe("trash and spam round trips", () => {
	it("conversation and message level trash/restore and spam/unspam", async () => {
		const a = await phoneWithLine("RT", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0), incoming(2, k, t0 + 1000)]);
		const path = `/conversations/${a.lineId}/${k}`;
		await v1(a.token, `${path}/trash`, { method: "POST", body: { trashed: true } });
		expect(conv(await list(a.token, "inbox"), k)).toBeUndefined();
		expect(conv(await list(a.token, "all"), k)).toBeUndefined();
		expect(conv(await list(a.token, "trash"), k)).toBeTruthy();
		expect((await threadOf(a.token, a.lineId, k, "?view=trash")).data.messages).toHaveLength(2);
		await v1(a.token, `${path}/trash`, { method: "POST", body: { trashed: false } });
		expect(conv(await list(a.token, "inbox"), k)).toMatchObject({ unread: 2 });
		expect(conv(await list(a.token, "trash"), k)).toBeUndefined();

		await v1(a.token, `${path}/spam`, { method: "POST", body: { spam: true } });
		expect(conv(await list(a.token, "inbox"), k)).toBeUndefined();
		expect(conv(await list(a.token, "spam"), k)).toBeTruthy();
		await v1(a.token, `${path}/spam`, { method: "POST", body: { spam: false } });
		expect(conv(await list(a.token, "inbox"), k)).toBeTruthy();
		expect(conv(await list(a.token, "spam"), k)).toBeUndefined();

		// Message level.
		const { data: t } = await threadOf(a.token, a.lineId, k);
		const newest = t.messages[1].id;
		await v1(a.token, "/messages/action", { method: "POST", body: { ids: [newest], action: "trash" } });
		expect(conv(await list(a.token, "inbox"), k)).toMatchObject({ snippet: "in 1", unread: 1 });
		expect(conv(await list(a.token, "trash"), k)).toMatchObject({ snippet: "in 2" });
		await v1(a.token, "/messages/action", { method: "POST", body: { ids: [newest], action: "restore" } });
		expect(conv(await list(a.token, "inbox"), k)).toMatchObject({ snippet: "in 2", unread: 2 });
		await v1(a.token, "/messages/action", { method: "POST", body: { ids: [newest], action: "spam" } });
		expect(conv(await list(a.token, "inbox"), k)).toMatchObject({ snippet: "in 1" });
		await v1(a.token, "/messages/action", { method: "POST", body: { ids: [newest], action: "unspam" } });
		expect(conv(await list(a.token, "inbox"), k)).toMatchObject({ snippet: "in 2", unread: 2 });
	});
});

describe("MMS", () => {
	it("keeps a group as one conversation, however its people are written, and says who wrote what", async () => {
		const a = await phoneWithLine("Phone", 1);
		const [one, two] = ["5552000001", "5552000002"];
		const key = `${one},${two}`;
		const t0 = Date.now() - 60_000;
		await upload(a.token, [
			incoming(-1, `+1 (555) 200-0001, +1${two}`, t0, { sender: `+1${one}`, body: "Picture" }),
			incoming(-2, `${two}, ${one}`, t0 + 1000, { sender: two }),
			incoming(-3, `+1${one}`, t0 + 2000),
		]);
		expect(conv(await list(a.token), key)).toMatchObject({ unread: 2 });
		expect(conv(await list(a.token), one)).toMatchObject({ unread: 1 });
		const { data: t } = await threadOf(a.token, a.lineId, key);
		expect(t.messages.map((m: any) => m.sender)).toEqual([`+1${one}`, two]);
		expect((await threadOf(a.token, a.lineId, one)).data.messages[0]).not.toHaveProperty("sender");
		const send = await v1(a.token, "/send", { method: "POST", body: { line: a.lineId, to: t.conversation.address, body: "Hi" } });
		expect(send).toMatchObject({ status: 202, data: { conversation: `${a.lineId}:${key}` } });
		const { items } = await (await device(a.token, "/outbox")).json<{ items: any[] }>();
		expect(items).toMatchObject([{ body: "Hi", address: `${two}, ${one}`, attachments: [] }]);
		const trash = await v1(a.token, "/messages/action", { method: "POST", body: { ids: [t.messages[1].id], action: "trash" } });
		expect(trash.data).toEqual({ changed: 1 });
	});

	it("moves a message to its group once it is downloaded", async () => {
		const a = await phoneWithLine("Phone", 1);
		const key = "5552000003,5552000004";
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(-1, "+15552000003", t0, { body: "Not downloaded yet" })]);
		await upload(a.token, [incoming(-1, "+15552000003, +15552000004", t0, { sender: "+15552000003", body: "Picture" })]);
		const now = await list(a.token);
		expect(conv(now, "5552000003")).toBeUndefined();
		expect(conv(now, key)).toMatchObject({ snippet: "Picture", unread: 1 });
	});
});

describe("more lines and drafts", () => {
	it("an unpaired phone's history stays readable but can't be sent on", async () => {
		const a = await phoneWithLine("Going away", 1);
		const cookie = await login();
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		const dev = (await v1(cookie, "/devices")).data.devices.find((d: any) => d.lines.some((l: any) => l.id === a.lineId));
		expect((await v1(cookie, `/devices/${dev.id}`, { method: "DELETE" })).status).toBe(200);
		expect((await device(a.token, "/me")).status).toBe(401);
		const t = await threadOf(cookie, a.lineId, k);
		expect(t.status).toBe(200);
		expect(t.data.conversation).toMatchObject({ canSend: false, lineOnline: false });
		expect((await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to: k, body: "x" } })).status).not.toBe(202);
	});

	it("drafts are per user and sending clears only the sender's", async () => {
		const a = await phoneWithLine("Drafts", 1);
		const cookie = await login();
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		const k = unique();
		await v1(cookie, "/drafts", { method: "PUT", body: { line: a.lineId, to: k, body: "owner draft" } });
		await v1(agent, "/drafts", { method: "PUT", body: { line: a.lineId, to: k, body: "agent draft" } });
		expect((await threadOf(cookie, a.lineId, k)).data.conversation.draft).toBe("owner draft");
		expect((await threadOf(agent, a.lineId, k)).data.conversation.draft).toBe("agent draft");
		await v1(agent, "/send", { method: "POST", body: { line: a.lineId, to: k, body: "sent" } });
		expect((await threadOf(agent, a.lineId, k)).data.conversation.draft).toBe(null);
		expect((await threadOf(a.token, a.lineId, k)).data.conversation.draft).toBe("owner draft");
		// The agent can't delete the owner's draft.
		const ownerDraft = conv(await list(cookie, "drafts"), k);
		await v1(agent, `/drafts/${ownerDraft.draftId}`, { method: "DELETE" });
		expect(conv(await list(cookie, "drafts"), k)).toBeTruthy();
	});

	it("replying doesn't mark read a message the phone hasn't uploaded yet", async () => {
		const a = await phoneWithLine("Reply", 1);
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		await v1(a.token, "/send", { method: "POST", body: { line: a.lineId, to: k, body: "hi" } });
		expect(conv(await list(a.token), k).unread).toBe(0);
		await upload(a.token, [incoming(2, k, Date.now() - 1000)]);
		expect(conv(await list(a.token), k).unread).toBe(1);
	});
});

describe("consistency details", () => {
	it("syncs more than 1000 states stamped with one time (one bulk update) from since=0", async () => {
		const cookie = await login();
		const u = await createUser(cookie, "agent", [{ line: 0, read: true }]);
		const stamp = Date.now() - 86_400_000;
		const stmt = env.DB.prepare("INSERT INTO messenger_conv_state (user_id, line_id, address_key, read_until, updated_at) VALUES (?, 1, ?, 0, ?)");
		const keys = Array.from({ length: 1500 }, (_, i) => `migrated${i}`);
		for (let i = 0; i < keys.length; i += 500) await env.DB.batch(keys.slice(i, i + 500).map((k) => stmt.bind(u.id, k, stamp)));
		const got = new Set<string>();
		let since = 0;
		for (let i = 0; i < 3; i++) {
			const res = (await v1(u.key, `/changes?since=${since}`)).data;
			for (const st of res.states) got.add(st.addressKey);
			since = res.cursor;
		}
		expect(got.size).toBe(1500);
		expect(since).toBeGreaterThan(stamp);
	}, 60_000);

	it("a thread's unread count covers the whole conversation, not just the page", async () => {
		const a = await phoneWithLine("Count", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [1, 2, 3, 4, 5].map((i) => incoming(i, k, t0 + i)));
		const t = (await threadOf(a.token, a.lineId, k, "?limit=2")).data;
		expect(t.messages).toHaveLength(2);
		expect(t.conversation.unread).toBe(5);
		expect(t.conversation.unread).toBe(conv(await list(a.token), k).unread);
	});

	it("/changes stops reporting a user's state on lines it can no longer read", async () => {
		const a = await phoneWithLine("Revoked", 1);
		const cookie = await login();
		const u = await createUser(cookie, "agent", [{ line: a.lineId, read: true }]);
		const k = unique();
		await upload(a.token, [incoming(1, k, Date.now() - 60_000)]);
		await state(u.key, a.lineId, k, { starred: true });
		expect((await v1(u.key, "/changes?since=0")).data.states.map((s: any) => s.addressKey)).toContain(k);
		await v1(cookie, `/users/${u.id}`, { method: "PATCH", body: { grants: [] } });
		expect((await v1(u.key, "/changes?since=0")).data.states).toEqual([]);
	});
});

describe("retries and lost responses", () => {
	it("a send retried with the same clientId is queued once", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const to = unique();
		const clientId = crypto.randomUUID();
		const first = await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to, body: "once", clientId } });
		expect(first.status).toBe(202);
		const again = await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to, body: "once", clientId } });
		expect(again.status).toBe(200);
		expect(again.data.id).toBe(first.data.id);
		const claimed = await (await device(a.token, "/outbox")).json<{ items: { id: string }[] }>();
		expect(claimed.items.filter((i) => i.id === first.data.id)).toHaveLength(1);
		expect(claimed.items).toHaveLength(1);
		// Another user may use the same clientId without clashing.
		const agent = await createAgent(cookie, [{ line: a.lineId, read: true, send: true }]);
		const other = await v1(agent, "/send", { method: "POST", body: { line: a.lineId, to, body: "mine", clientId } });
		expect(other.status).toBe(202);
		expect(other.data.id).not.toBe(first.data.id);
	});

	it("an item claimed but never confirmed is handed out again, then fails instead of hanging", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const { data } = await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to: unique(), body: "hi" } });
		const claim = async () => (await (await device(a.token, "/outbox")).json<{ items: { id: string }[] }>()).items.map((i) => i.id);
		expect(await claim()).toEqual([data.id]);
		expect(await claim()).toEqual([]); // still leased
		const age = () => env.DB.prepare("UPDATE messenger_outbox SET updated_at = updated_at - 11 * 60000 WHERE id = ?").bind(data.id).run();
		for (let i = 2; i <= 4; i++) {
			await age();
			expect(await claim()).toEqual([data.id]);
		}
		await age();
		expect(await claim()).toEqual([]);
		const st = await v1(cookie, `/outbox/${data.id}`);
		expect(st.data.status).toBe("failed");
		// A late confirmation still wins.
		await device(a.token, `/outbox/${data.id}`, { method: "POST", body: JSON.stringify({ status: "sent" }) });
		expect((await v1(cookie, `/outbox/${data.id}`)).data.status).toBe("sent");
	});

	it("another phone's leased item is never handed to this phone", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const b = await phoneWithLine("Phone B", 2);
		const cookie = await login();
		const { data } = await v1(cookie, "/send", { method: "POST", body: { line: a.lineId, to: unique(), body: "hi" } });
		await device(a.token, "/outbox");
		await env.DB.prepare("UPDATE messenger_outbox SET updated_at = updated_at - 11 * 60000 WHERE id = ?").bind(data.id).run();
		const items = (await (await device(b.token, "/outbox")).json<{ items: { id: string }[] }>()).items;
		expect(items.map((i) => i.id)).not.toContain(data.id);
	});

	it("a notification's mark-as-read reads only up to that message", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, k, t0), incoming(2, k, t0 + 1000)]);
		const r = await state(a.token, a.lineId, k, { read: true, until: t0 });
		expect(r.data.readUntil).toBe(t0);
		expect(conv(await list(a.token), k).unread).toBe(1);
		// until never moves the mark back.
		await state(a.token, a.lineId, k, { read: true });
		await state(a.token, a.lineId, k, { read: true, until: t0 });
		expect(conv(await list(a.token), k).unread).toBe(0);
	});

	it("a reused phone message id with a new date drops the old message's trash/spam flags", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const k = unique();
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(7, k, t0)]);
		await v1(cookie, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
		expect(conv(await list(cookie, "trash"), k)).toBeTruthy();
		// The phone deleted it locally; Android later reuses local id 7 for a brand new message.
		await upload(a.token, [incoming(7, k, t0 + 5000, { body: "new one" })]);
		expect(conv(await list(cookie), k)?.snippet).toBe("new one");
		// A plain re-upload of the same message keeps its flags.
		await v1(cookie, `/conversations/${a.lineId}/${k}/trash`, { method: "POST", body: { trashed: true } });
		await upload(a.token, [incoming(7, k, t0 + 5000, { body: "new one" })]);
		expect(conv(await list(cookie), k)).toBeUndefined();
	});

	it("clearing a draft on a line also clears the one saved before a line was picked", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const to = unique();
		await v1(cookie, "/drafts", { method: "PUT", body: { to, body: "unlined" } });
		await v1(cookie, "/drafts", { method: "PUT", body: { line: a.lineId, to, body: "" } });
		const drafts = await list(cookie, "drafts");
		expect(drafts.items.find((d: any) => d.addressKey === to)).toBeUndefined();
	});
});

describe("the Unread view", () => {
	it("lists only conversations with an unread incoming message, and the drawer counts them", async () => {
		const a = await phoneWithLine("Phone A", 1);
		const cookie = await login();
		const [ku, kr, ks] = [unique(), unique(), unique()];
		const t0 = Date.now() - 60_000;
		await upload(a.token, [incoming(1, ku, t0), incoming(2, kr, t0), { ...incoming(3, ks, t0), type: 2 }]);
		await state(cookie, a.lineId, kr, { read: true });
		const before = (await viewsOf(cookie))("unread");
		expect(before).toMatchObject({ name: "Unread", icon: "unread" });
		const keys = (await list(cookie, "unread")).items.map((c: any) => c.addressKey);
		expect(keys).toContain(ku);
		expect(keys).not.toContain(kr); // read
		expect(keys).not.toContain(ks); // only my own message
		// Reading it takes it out of the view and lowers the count.
		await state(cookie, a.lineId, ku, { read: true });
		expect((await list(cookie, "unread")).items.map((c: any) => c.addressKey)).not.toContain(ku);
		expect((await viewsOf(cookie))("unread").unread).toBe(before.unread - 1);
	});
});
