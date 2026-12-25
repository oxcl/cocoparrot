import { describe, expect, it } from "vitest";
import { itemPush, noticePush, syncPush, type CocoItem } from "../src";

const item: CocoItem = {
	app: "sms",
	id: "dev1:42",
	container: "7",
	containerName: "Work SIM",
	thread: "7:5551234567",
	date: 1_700_000_000_000,
	title: "+1 555 123 4567",
	who: "+1 555 123 4567",
	snippet: "x".repeat(1500),
	unread: true,
	fromMe: false,
	data: { lineId: 7, localId: 42 },
};

describe("push payloads", () => {
	it("kind=item: every value a string, the preview capped", () => {
		const p = itemPush(item, { preview: true });
		expect(p).toEqual({
			kind: "item",
			app: "sms",
			id: "dev1:42",
			container: "7",
			containerName: "Work SIM",
			thread: "7:5551234567",
			date: "1700000000000",
			title: "+1 555 123 4567",
			who: "+1 555 123 4567",
			snippet: "x".repeat(1000),
			unread: "true",
			data: '{"lineId":7,"localId":42}',
		});
		for (const v of Object.values(p)) expect(typeof v).toBe("string");
	});

	it("without preview, title, who and snippet stay off the wire", () => {
		const p = itemPush({ ...item, unread: false }, { preview: false });
		expect(Object.keys(p).sort()).toEqual(["app", "container", "containerName", "data", "date", "id", "kind", "thread", "unread"]);
		expect(p.unread).toBe("false");
	});

	it("kind=sync and kind=notice", () => {
		expect(syncPush("sms")).toEqual({ kind: "sync", app: "sms" });
		expect(noticePush("mail", "storage", "almost full")).toEqual({ kind: "notice", app: "mail", notice: "storage", message: "almost full" });
	});
});
