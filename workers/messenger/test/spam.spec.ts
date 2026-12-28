// The spam filter: /api/v1/spam with the fake Coco AI behind AI, and texts a phone uploads as spam.
import { env } from "cloudflare:test";
import { expect, it } from "vitest";
import { capturePushes, conv, incoming, pair, phoneWithLine, pushToken, setPush, settle, signIn, unique, upload, v1 } from "./helpers";

const ask = async (text: unknown, token = signIn()) => {
	const r = await v1(token, "/spam", { method: "POST", body: { from: "+15550100", text } });
	return { status: r.status, spam: r.data?.spam };
};

it("says what is spam; what nobody can judge isn't", async () => {
	expect(await ask("SPAM")).toEqual({ status: 200, spam: true });
	for (const text of ["See you at five", "SPAM UNAVAILABLE", "SPAM REFUSED"]) expect(await ask(text)).toEqual({ status: 200, spam: false });
	expect((await ask("")).status).toBe(400);
	expect((await ask(5)).status).toBe(400);
	const e = env as { AI?: unknown };
	const ai = e.AI;
	e.AI = undefined;
	try {
		expect(await ask("SPAM")).toEqual({ status: 200, spam: false });
	} finally {
		e.AI = ai;
	}
});

it("spam a phone uploads is only in Spam, and no other phone hears of it", async () => {
	await capturePushes(async (pushes) => {
		const a = await phoneWithLine("Phone", 1);
		const other = await pair("Other phone");
		const token = pushToken();
		await setPush(other, { transport: "unified", token });
		const key = unique();
		pushes.length = 0;
		const text = incoming(1, key, Date.now() - 1000, { spam: true });
		await upload(a.token, [text]);
		await settle();
		expect(pushes.filter((p) => p.token === token && (p.data as { kind: string }).kind === "item")).toEqual([]);
		const has = async (view: string) => !!conv((await v1(a.token, `/conversations?view=${view}`)).data, key.toLowerCase());
		expect([await has("spam"), await has("inbox")]).toEqual([true, false]);
		expect((await v1(a.token, "/changes?since=0")).data.messages.find((m: any) => m.addressKey === key.toLowerCase())).toMatchObject({ spam: true });
		// Not spam after all: uploading it again changes nothing about that.
		await v1(a.token, `/conversations/${a.lineId}/${key}/spam`, { method: "POST", body: { spam: false } });
		await upload(a.token, [text]);
		expect([await has("spam"), await has("inbox")]).toEqual([false, true]);
	});
});
