// The web app itself: public/app.js and its modules in a DOM, against a server that answers from memory.
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { script } from "../../../../packages/web-ui/src/client";

let phone = false;
let failSearch = false;
let reloadedWhileOpen = false;
let sent = [];
let searches = [];
let agent; // the lines /api/search/agent answers, or a Response
let messages = [];
let asked = []; // the paths the page asked for
let socket; // the page's newest WebSocket

const row = (id, over = {}) => ({ id, account_id: 1, from_addr: `${id} <${id}@example.com>`, to_addr: "me@example.org", subject: `Subject ${id}`, snippet: "hello", internal_date: 1_000_000 + Number(id.slice(1)), unread: 0, tier: "normal", delivery: null, ...over });
const accounts = [
	{ id: 1, email: "me@example.org", provider: "google", status: "ok", tier: "normal" },
	{ id: 2, email: "other@example.org", provider: "google", status: "ok", tier: "normal" },
];
const tiers = [{ id: "urgent", name: "Urgent" }, { id: "normal", name: "Normal" }];

function server(url, { method = "GET", body } = {}) {
	const { pathname: path, searchParams } = new URL(url, "http://mail.test");
	const json = body ? JSON.parse(body) : undefined;
	asked.push(path);
	if (path === "/api/me") return { kind: "owner", name: "Owner", scopes: ["read", "seen", "organize", "send", "connect"] };
	if (path === "/api/accounts") return accounts;
	if (path === "/api/views") return { tiers, groups: [{ views: [{ id: "inbox", name: "Inbox", unread: 1 }] }] };
	if (path === "/api/notices") return [];
	if (path === "/api/inbox") return { items: messages, hasMore: false };
	if (path === "/api/search") searches.push(Object.fromEntries(searchParams));
	if (path === "/api/search/agent") {
		searches.push(json);
		return agent instanceof Response ? agent : new Response(agent.map((line) => `${JSON.stringify(line)}\n`).join(""));
	}
	if (path === "/api/search") return failSearch ? new Error("boom") : { items: messages.map((data) => ({ data })), next: null };
	if (path === "/api/send") return sent.push(json), { ok: true };
	const [, id, action] = /^\/api\/messages\/1\/(m\d+)(?:\/(\w+))?$/.exec(path) ?? [];
	if (id && action === "modify") {
		if (json.remove?.includes("INBOX")) messages = messages.filter((m) => m.id !== id);
		return { ok: true };
	}
	if (id && action === "tier") return (messages.find((m) => m.id === id).tier = json.tier), { ok: true };
	if (id && !action) return { id, from: `${id}@example.com`, to: "me@example.org", subject: `Subject ${id}`, text: "hello", labels: ["INBOX"], attachments: [], threadId: `thread-${id}`, messageId: `<${id}@x>` };
	throw new Error(`no answer for ${method} ${path}?${searchParams}`);
}

const until = (check) => vi.waitFor(check, { timeout: 3000, interval: 10 });
const $ = (selector) => document.querySelector(selector);
const button = (text, scope = document) => [...scope.querySelectorAll("button")].find((b) => b.textContent === text || b.title === text);

beforeAll(() => {
	new Function(`${script}\nglobalThis.coco = coco;`)();
	vi.stubGlobal("WebSocket", class { constructor() { socket = this; } send() {} close() { this.closed = true; } });
	vi.stubGlobal("IntersectionObserver", class { observe() {} disconnect() {} });
	vi.stubGlobal("ResizeObserver", class { observe() {} });
	vi.stubGlobal("matchMedia", (query) => ({ matches: phone && query.includes("max-width"), addEventListener() {} }));
	vi.stubGlobal("fetch", async (url, options) => {
		const answer = server(url, options);
		if (answer instanceof Response) return answer;
		return answer instanceof Error ? new Response(answer.message, { status: 500 }) : Response.json(answer);
	});
});

beforeEach(async () => {
	phone = failSearch = false;
	sent = [];
	searches = [];
	agent = [];
	sessionStorage.clear();
	messages = [row("m3"), row("m2"), row("m1")];
	history.replaceState(reloadedWhileOpen ? { covered: true } : null, "");
	document.body.innerHTML = '<div id="app"></div>';
	vi.resetModules();
	await import("../../public/app.js");
	await until(() => expect(document.querySelectorAll(".row")).toHaveLength(3));
});

async function open(id) {
	$(`.row[data-key="1/${id}"] .row-main`).click();
	await until(() => expect($(".message-head h1")?.textContent).toBe(`Subject ${id}`));
}

describe("the open message", () => {
	it("gives the list back on a phone once it is archived", async () => {
		phone = true;
		await open("m2");
		expect($(".panes").dataset.open).toBe("detail");
		button("Archive", $(".tools")).click();
		await until(() => expect($(".panes").dataset.open).toBe("list"));
		expect($(".message-head")).toBeNull();
		expect(document.querySelectorAll(".row")).toHaveLength(2);
	});

	describe("after a reload with one open", () => {
		beforeAll(() => {
			reloadedWhileOpen = true;
		});
		afterAll(() => {
			reloadedWhileOpen = false;
		});

		it("is still left by the phone's Back", async () => {
			phone = true;
			const push = vi.spyOn(history, "pushState");
			await open("m2");
			expect(push).toHaveBeenCalledOnce();
			push.mockRestore();
		});
	});

	it("shows the tier it was just moved to", async () => {
		await open("m2");
		expect($(".message-head .pill").textContent).toBe("Normal");
		button("Urgent", $(".tools .menu")).click();
		await until(() => expect($(".message-head .pill").textContent).toBe("Urgent"));
	});

	it("stays open when Escape empties the search field", async () => {
		await open("m2");
		$("input[name=q]").dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
		expect($(".message-head")).not.toBeNull();
	});
});

describe("staying up to date", () => {
	let hidden, shown, now, beat;
	const show = (visible) => {
		hidden = !visible;
		shown.forEach((listener) => listener());
	};
	const says = (event) => socket.onmessage({ data: JSON.stringify(event) });
	const quiet = () => new Promise((r) => setTimeout(r, 150));
	const ALL = ["/api/accounts", "/api/inbox", "/api/notices", "/api/views"];
	const askedFor = (paths) => until(() => expect([...asked].sort()).toEqual(paths));

	// The page once more, with its clock, its visibility and its heartbeat in the test's hands.
	beforeEach(async () => {
		hidden = false;
		shown = [];
		now = 1_000_000;
		vi.spyOn(Date, "now").mockImplementation(() => now);
		vi.spyOn(document, "hidden", "get").mockImplementation(() => hidden);
		const listen = document.addEventListener.bind(document);
		vi.spyOn(document, "addEventListener").mockImplementation((type, listener, options) => (type === "visibilitychange" ? void shown.push(listener) : listen(type, listener, options)));
		vi.spyOn(globalThis, "setInterval").mockImplementation((run) => void (beat = run));
		document.body.innerHTML = '<div id="app"></div>';
		vi.resetModules();
		await import("../../public/app.js");
		await until(() => expect(shown).toHaveLength(1));
		await quiet();
		asked = [];
	});
	afterEach(() => vi.restoreAllMocks());

	it("shows at once what was read elsewhere, asking for the counts and the list only", async () => {
		expect($(".row.unread")).toBeNull();
		messages[0].unread = 1;
		says({ type: "mailbox", accountId: 1 });
		await until(() => expect($(".row.unread")).not.toBeNull());
		expect(asked.sort()).toEqual(["/api/inbox", "/api/views"]);
	});

	it("answers a burst of events with one refresh", async () => {
		for (let i = 0; i < 20; i++) says({ type: "mailbox", accountId: 1 });
		await quiet();
		expect(asked.sort()).toEqual(["/api/inbox", "/api/views"]);
	});

	it("hidden, keeps only the count in its title, and has everything once it is shown", async () => {
		show(false);
		says({ type: "mailbox", accountId: 1 });
		await askedFor(["/api/views"]);
		asked = [];
		show(true);
		await askedFor(ALL);
	});

	it("asks for nothing when it was away for a moment and nothing changed", async () => {
		show(false);
		show(true);
		await quiet();
		expect(asked).toEqual([]);
		now += 61_000;
		show(true);
		await askedFor(ALL);
	});

	it("gives up a connection that no longer answers, and catches up on the next", async () => {
		const first = socket;
		first.readyState = 1;
		beat();
		first.onmessage({ data: "pong" });
		beat();
		expect(first.closed).toBeUndefined();
		beat(); // no pong since the last one
		expect(first.closed).toBe(true);
		await vi.waitFor(() => expect(socket).not.toBe(first), { timeout: 4000 });
		socket.onopen();
		await askedFor(ALL);
	});
});

describe("search", () => {
	it("asks again on Try again", async () => {
		failSearch = true;
		$("input[name=q]").value = "subject";
		$("form.search").requestSubmit();
		await until(() => expect(button("Try again")).toBeDefined());
		failSearch = false;
		button("Try again").click();
		await until(() => expect(document.querySelectorAll(".row")).toHaveLength(3));
	});

	const type = async (words) => {
		$("input[name=q]").value = words;
		$("form.search").requestSubmit();
		await until(() => expect($(".ai-row, .empty [data-ai]")).not.toBeNull());
	};
	const chip = (id) => $(`[data-chip="${id}"]`);

	it("narrows down by the chips, with and without words, until they are cleared", async () => {
		await type("subject");
		chip("sent").click();
		await until(() => expect(searches.at(-1)).toMatchObject({ q: "subject is:sent" }));
		chip("account").click();
		button("other@example.org", $("dialog.picker")).click();
		await until(() => expect(searches.at(-1)).toMatchObject({ q: "subject is:sent", container: "2" }));
		expect($("dialog.picker")).toBeNull();
		$("input[name=q]").value = "";
		$("input[name=q]").dispatchEvent(new Event("search"));
		await until(() => expect(searches.at(-1)).toMatchObject({ q: "is:sent", container: "2" }));
		button("Clear search").click();
		await until(() => expect($(".list-title h1").textContent).toBe("Inbox"));
		expect($(".chips")).toBeNull();
	});

	it("takes a contact from the list", async () => {
		await type("subject");
		chip("with").click();
		button("m2", $("dialog.picker")).click();
		await until(() => expect(searches.at(-1).q).toBe("subject with:m2@example.com"));
	});

	it("shows what the AI found in place of the results, and gives those back", async () => {
		agent = [
			{ type: "progress", text: "Searching" },
			{ type: "result", note: "One flight.", items: [{ item: { data: messages[1] }, preview: "Your flight <b>", highlights: [[5, 11]], written: true }] },
		];
		await type("trip");
		button("Search with AI").click();
		await until(() => expect($(".ai-bar h1")?.textContent).toBe("AI results"));
		expect(searches.at(-1)).toMatchObject({ q: "trip", container: null });
		expect(document.querySelectorAll(".row")).toHaveLength(1);
		expect($(".row .snippet").textContent).toBe("Your flight <b>");
		expect($(".row mark").textContent).toBe("flight");
		expect($(".row .spark")).not.toBeNull();
		await open("m2");
		button("Show normal results").click();
		await until(() => expect(document.querySelectorAll(".row")).toHaveLength(3));
	});

	it("shows what the AI finds while it searches on, and keeps it when it is stopped or cut off", async () => {
		let write;
		const stream = () => new Response(new ReadableStream({ start: (c) => void (write = (line) => (line ? c.enqueue(new TextEncoder().encode(`${JSON.stringify(line)}\n`)) : c.close())) }));
		const found = (m, preview) => ({ type: "found", items: [{ item: { data: m }, preview, highlights: [], written: false }] });
		agent = stream();
		await type("trip");
		button("Search with AI").click();
		await until(() => expect($("[data-stop]")).not.toBeNull());
		write(found(messages[1], "one"));
		await until(() => expect($(".row .snippet")?.textContent).toBe("one"));
		write({ type: "progress", text: "Searching on" });
		write(found(messages[2], "two"));
		await until(() => expect(document.querySelectorAll(".row")).toHaveLength(2));
		expect($(".ai-bar .step").textContent).toBe("Searching on…");
		button("Stop").click();
		expect($(".ai-bar h1").textContent).toBe("AI results");
		expect($(".ai-bar p").textContent).toContain("may be more");
		expect(document.querySelectorAll(".row")).toHaveLength(2);
		button("Show normal results").click();
		await until(() => expect(document.querySelectorAll(".row")).toHaveLength(3));
		agent = stream();
		button("Search with AI").click();
		await until(() => expect($("[data-stop]")).not.toBeNull());
		write(found(messages[0], "three"));
		write(null);
		await until(() => expect($(".ai-bar p")?.textContent).toContain("interrupted"));
		expect(document.querySelectorAll(".row")).toHaveLength(1);
	});

	it("says why the AI couldn't, and doesn't offer it where there is none", async () => {
		agent = [{ type: "error", message: "The AI can't be reached right now." }];
		await type("trip");
		button("Search with AI").click();
		await until(() => expect($(".ai-state[role=alert] p")?.textContent).toBe("The AI can't be reached right now."));
		agent = Response.json({ error: "ai_off" }, { status: 501 });
		button("Try again").click();
		await until(() => expect(document.querySelectorAll(".row")).toHaveLength(3));
		expect($("[data-ai]")).toBeNull();
	});
});

describe("a reply", () => {
	const reply = async (account) => {
		await open("m2");
		button("Reply", $(".replybar")).click();
		$("dialog.compose select[name=account]").value = String(account);
		$("dialog.compose form").requestSubmit();
		await until(() => expect(sent).toHaveLength(1));
		return sent[0];
	};

	it("goes on in its conversation", async () => {
		expect(await reply(1)).toMatchObject({ account: 1, threadId: "thread-m2" });
	});

	it("sent from another mailbox leaves that mailbox's conversation behind", async () => {
		const mail = await reply(2);
		expect(mail.account).toBe(2);
		expect(mail.threadId).toBeUndefined();
		expect(mail.inReplyTo).toBe("<m2@x>");
	});
});
