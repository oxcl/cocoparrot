import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LIVE_JS } from "../src/live-script";

class FakeSocket {
	static all: FakeSocket[] = [];
	readyState = 0;
	sent: string[] = [];
	onclose?: (e: { code: number }) => void;
	onmessage?: (e: { data: string }) => void;
	constructor(readonly url: string) {
		FakeSocket.all.push(this);
	}
	send(text: string) {
		this.sent.push(text);
	}
	close() {
		this.readyState = 3;
	}
	/** The server's side. */
	open(rev: number) {
		this.readyState = 1;
		this.says({ rev });
	}
	says(what: object | string) {
		this.onmessage?.({ data: typeof what === "string" ? what : JSON.stringify(what) });
	}
	drop(code = 1006) {
		this.readyState = 3;
		this.onclose?.({ code });
	}
}

/** A tab: what it listens to, and whether it is shown. */
function tab(since: number, update: (topics: string[] | null) => unknown) {
	const listeners: Record<string, () => void> = {};
	const listen = (type: string, fn: () => void) => void (listeners[type] = fn);
	const document = { hidden: false, addEventListener: listen };
	new Function("document", "location", "WebSocket", "addEventListener", `${LIVE_JS}; return live;`)(document, { href: "https://app.test/c/1?x" }, FakeSocket, listen)("/live", since, update);
	return {
		show(on: boolean) {
			document.hidden = !on;
			listeners.visibilitychange();
		},
		online: () => listeners.online(),
	};
}
const socket = () => FakeSocket.all.at(-1)!;
const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);

describe("the live client", () => {
	beforeEach(() => {
		FakeSocket.all = [];
		vi.useFakeTimers();
	});
	afterEach(() => void vi.useRealTimers());

	it("asks for nothing while nothing changes", async () => {
		const update = vi.fn();
		tab(100, update);
		expect(socket().url).toBe("wss://app.test/live");
		socket().open(90);
		for (let i = 0; i < 20; i++) {
			await pass(30_000);
			socket().says("pong:90");
		}
		expect(update).not.toHaveBeenCalled();
		expect(FakeSocket.all).toHaveLength(1);
		expect(socket().sent).toHaveLength(20);
	});

	it("updates once for changes close together, with what they are about", async () => {
		const update = vi.fn();
		tab(100, update);
		socket().open(90);
		socket().says({ rev: 110, after: 90, topics: ["a"] });
		socket().says({ rev: 111, after: 110, topics: ["b", "a"] });
		await pass(100);
		expect(update.mock.calls).toEqual([[["a", "b"]]]);
	});

	it("updates everything after missing something: before it connected, in between, or found by a ping", async () => {
		const update = vi.fn();
		tab(100, update);
		socket().open(105);
		await pass(100);
		socket().says({ rev: 130, after: 120, topics: ["a"] });
		await pass(100);
		await pass(30_000);
		socket().says("pong:140");
		await pass(100);
		expect(update.mock.calls).toEqual([[null], [null], [null]]);
	});

	it("runs one update at a time, and one more for what changed meanwhile", async () => {
		let finish = () => {};
		const update = vi.fn(() => new Promise<void>((r) => (finish = r)));
		tab(100, update);
		socket().open(90);
		socket().says({ rev: 110, after: 90, topics: ["a"] });
		await pass(100);
		socket().says({ rev: 111, after: 110, topics: ["b"] });
		await pass(1000);
		expect(update).toHaveBeenCalledTimes(1);
		finish();
		await pass(100);
		expect(update).toHaveBeenLastCalledWith(["b"]);
	});

	it("asks again for an update that failed or had to wait", async () => {
		const update = vi.fn<() => unknown>().mockRejectedValueOnce(new Error("offline")).mockReturnValueOnce(false);
		tab(100, update);
		socket().open(110);
		await pass(100);
		expect(update).toHaveBeenCalledTimes(1);
		for (const n of [2, 3, 3]) {
			await pass(30_000);
			socket().says("pong:110");
			await pass(100);
			expect(update).toHaveBeenCalledTimes(n);
		}
	});

	it("leaves a hidden tab alone until it is shown", async () => {
		const update = vi.fn();
		const t = tab(100, update);
		socket().open(90);
		t.show(false);
		socket().says({ rev: 110, after: 90, topics: ["a"] });
		await pass(5000);
		expect(update).not.toHaveBeenCalled();
		socket().drop();
		await pass(60_000);
		expect(FakeSocket.all).toHaveLength(1);
		t.show(true);
		await pass(100);
		expect(update.mock.calls).toEqual([[["a"]]]);
		expect(FakeSocket.all).toHaveLength(2);
	});

	it("notices a connection that died without a word", async () => {
		const update = vi.fn();
		tab(100, update);
		socket().open(90);
		await pass(30_000 + 8000 + 1000);
		expect(FakeSocket.all[0].readyState).toBe(3);
		expect(FakeSocket.all).toHaveLength(2);
		socket().open(110);
		await pass(100);
		expect(update.mock.calls).toEqual([[null]]);
	});

	it("waits longer after every failure, and connects at once when the network is back", async () => {
		const t = tab(100, vi.fn());
		for (const wait of [1000, 2000, 4000, 8000, 16_000, 30_000, 30_000]) {
			const before = FakeSocket.all.length;
			socket().drop();
			await pass(wait - 1);
			expect(FakeSocket.all).toHaveLength(before);
			await pass(1);
			expect(FakeSocket.all).toHaveLength(before + 1);
		}
		socket().drop();
		t.online();
		expect(FakeSocket.all).toHaveLength(9);
	});

	it("reads the page and stays away when the sign-in is over", async () => {
		const update = vi.fn();
		tab(100, update);
		socket().open(90);
		socket().drop(4001);
		await pass(120_000);
		expect(update.mock.calls).toEqual([[null]]);
		expect(FakeSocket.all).toHaveLength(1);
	});
});
