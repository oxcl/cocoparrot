import { createExecutionContext, env, SELF, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { web } from "../src/web";
import { BASE, createUser, login, phoneWithLine, unique, upload } from "./helpers";

const page = async (cookie: string, path: string) => {
	const res = await SELF.fetch(`${BASE}${path}`, { headers: { cookie }, redirect: "manual" });
	return { status: res.status, location: res.headers.get("location"), headers: res.headers, html: await res.text() };
};
const post = async (cookie: string, path: string, form: Record<string, string>) => {
	const res = await SELF.fetch(`${BASE}${path}`, {
		method: "POST",
		headers: { cookie, origin: BASE, "content-type": "application/x-www-form-urlencoded" },
		body: new URLSearchParams(form).toString(),
		redirect: "manual",
	});
	return { status: res.status, location: res.headers.get("location"), html: await res.text() };
};

/** A line with two conversations: +15550001111 and Shop. */
async function mailbox() {
	const { token, lineId } = await phoneWithLine(`Web phone ${unique()}`);
	const t = Date.now();
	await upload(token, [
		{ localId: 1, subId: 1, address: "+15550001111", body: "Hello <b>there</b>", date: t - 2000, type: 1, read: false },
		{ localId: 2, subId: 1, address: "Shop", body: "Your parcel is ready", date: t - 1000, type: 1, read: false },
	]);
	return { cookie: await login(), lineId, person: `/c/${lineId}/5550001111` };
}

describe("web app", () => {
	it("serves its stylesheet and script without a sign-in, and forbids anything inline", async () => {
		for (const path of ["/coco.css", "/coco.js", "/parrot.svg"]) expect((await SELF.fetch(BASE + path)).status).toBe(200);
		const r = await SELF.fetch(`${BASE}/login`);
		expect(r.headers.get("content-security-policy")).toContain("script-src 'self'; style-src 'self'");
		expect(r.headers.get("referrer-policy")).toBe("same-origin"); // no-referrer makes browsers post forms with "Origin: null"
		const { cookie, person } = await mailbox();
		for (const path of ["/v/inbox", person, "/compose", "/settings"]) {
			const { status, html } = await page(cookie, path);
			expect(status, path).toBe(200);
			expect(html, path).not.toMatch(/ style="|<style|<script(?! src=)/);
		}
	});

	it("sends signed-out visitors to the sign-in page", async () => {
		expect((await page("", "/v/inbox")).location).toBe("/login");
	});

	it("keeps the list a conversation was opened from beside it", async () => {
		const { cookie, lineId, person } = await mailbox();
		const list = await page(cookie, `/v/line:${lineId}?q=hello`);
		const href = `${person}?view=line%3A${lineId}&amp;q=hello`;
		expect(list.html).toContain(`href="${href}"`);
		const open = await page(cookie, href.replace("&amp;", "&"));
		expect(open.html).toContain("Hello &lt;b&gt;there&lt;/b&gt;");
		expect(open.html).toMatch(new RegExp(`href="${href.replace("?", "\\?")}" aria-current="true"`));
		expect(open.html).not.toContain("Your parcel is ready"); // the search still filters the list
		expect(open.html).toContain(`href="/v/line%3A${lineId}?q=hello" data-close`);
	});

	it("stars in place, and goes back to the same list after archiving, reporting spam and deleting", async () => {
		const { cookie, lineId, person } = await mailbox();
		const view = `?view=line%3A${lineId}`;
		const star = await post(cookie, `${person}/state${view}`, { field: "starred", value: "1" });
		expect(star.location).toBe(person + view);
		expect((await page(cookie, person + view)).html).toContain('aria-label="Unstar"');
		for (const [kind, form] of [
			["state", { field: "archived", value: "1" }],
			["state", { field: "read", value: "0" }],
			["flag", { flag: "spam", value: "1" }],
			["flag", { flag: "spam", value: "0" }],
			["flag", { flag: "trashed", value: "1" }],
		] as const)
			expect((await post(cookie, `${person}/${kind}${view}`, form)).location).toBe(`/v/line%3A${lineId}`);
		const trashed = await page(cookie, `${person}?view=trash`);
		expect(trashed.html).toContain('aria-label="Restore"');
		expect((await post(cookie, `${person}/flag?view=trash`, { flag: "trashed", value: "0" })).location).toBe("/v/trash");
	});

	it("writes a message or a draft from the dialog over the list", async () => {
		const { cookie, lineId } = await mailbox();
		const compose = await page(cookie, `/compose?line=${lineId}&to=%2B15550002222&body=Hi`);
		expect(compose.html).toContain('role="dialog"');
		expect(compose.html).toContain('value="+15550002222"');
		const to = "+15550002222";
		expect((await post(cookie, "/send", { line: String(lineId), to, body: "Later", action: "draft" })).location).toBe("/v/drafts");
		expect((await page(cookie, "/v/drafts")).html).toContain(`/compose?line=${lineId}&amp;to=%2B15550002222&amp;body=Later&amp;view=drafts`);
		const sent = await post(cookie, "/send", { line: String(lineId), to, body: "Now", action: "send" });
		expect(sent.location).toBe(`/c/${lineId}/5550002222`);
		expect((await page(cookie, sent.location!)).html).toContain("msg out waiting");
	});

	it("says what was saved in the settings", async () => {
		const { cookie, lineId } = await mailbox();
		const renamed = await post(cookie, `/settings/lines/${lineId}`, { label: "Work SIM" });
		expect(renamed.location).toBe("/settings?done=line");
		const html = (await page(cookie, renamed.location!)).html;
		expect(html).toContain("Name saved");
		expect(html).toContain("Work SIM");
		const user = await createUser(cookie, "member", []);
		const saved = await post(cookie, `/settings/users/${user.id}`, { action: "grants", [`${lineId}.send`]: "on" });
		expect(saved.location).toBe("/settings?done=permissions");
		expect((await page(cookie, "/settings")).html).toMatch(new RegExp(`name="${lineId}.read"[^>]* checked`));
	});

	it("shows a new API key once, with this server's own address", async () => {
		const { cookie } = await mailbox();
		const made = await post(cookie, "/settings/keys", { name: "cli" });
		expect(made.html).toContain(`${BASE}/api/v1/`);
		expect(made.html).toContain("won&#39;t be shown again");
	});

	it("shows a refusal of Coco Auth as a page with a way back", async () => {
		const { cookie } = await mailbox();
		const username = `taken-${unique()}`.toLowerCase();
		await post(cookie, "/settings/users", { username, kind: "agent" });
		const again = await post(cookie, "/settings/users", { username, kind: "agent" });
		expect(again.status).toBe(409);
		expect(again.html).toContain("username_taken");
		expect(again.html).toContain("Back to messages");
	});

	it("says which way each phone gets its pushes", async () => {
		const { cookie } = await mailbox();
		expect((await page(cookie, "/settings")).html).toContain("Checks now and then");
	});
});

describe("search on the web", () => {
	const ai = (path: string, body?: unknown) => env.AI.fetch(`https://ai${path}`, body ? { method: "POST", body: JSON.stringify(body) } : undefined);
	const search = async (cookie: string, form: Record<string, string>, accept = "text/html") => {
		const res = await SELF.fetch(`${BASE}/search/agent`, {
			method: "POST",
			headers: { cookie, origin: BASE, accept, "content-type": "application/x-www-form-urlencoded" },
			body: new URLSearchParams(form).toString(),
		});
		return { status: res.status, type: res.headers.get("content-type"), body: await res.text() };
	};

	it("filters the list with chips, and keeps them on links and the search field", async () => {
		const { cookie, person } = await mailbox();
		const { html } = await page(cookie, "/v/inbox?q=ready&is=received&date=today");
		expect(html).toContain("Your parcel is ready");
		expect(html).not.toContain("there");
		expect(html).toContain('<input type="hidden" name="is" value="received"');
		expect(html).toContain('href="/v/inbox?q=ready&amp;date=today"'); // the Received chip removes itself
		expect((await page(cookie, "/v/inbox?is=sent")).html).toContain("Nothing found.");
		const open = await page(cookie, `${person}?q=hello&unread=1`);
		expect(open.html).toContain('href="/v/inbox?q=hello&amp;unread=1" data-close');
	});

	it("takes a Shamsi range and shows it in both calendars", async () => {
		const { cookie } = await mailbox();
		const { html } = await page(cookie, "/v/inbox?date=custom&cal=jalali&sy=1405&sm=7&sd=9&ey=1405&em=7&ed=13");
		expect(html).toContain("1 – 5 October 2026 · 9 – 13 Mehr 1405");
		// Each chosen day also stands in the other calendar beside its field.
		expect(html).toContain('<output class="other-day" data-day="from" data-cal="gregorian">9 Mehr 1405</output>');
		expect(html).toContain('<output class="other-day" data-day="e" data-cal="jalali">5 October 2026</output>');
	});

	it("offers the AI search only once there are words, with or without results", async () => {
		const { cookie } = await mailbox();
		expect((await page(cookie, "/v/inbox")).html).not.toContain("Search with AI");
		expect((await page(cookie, "/v/inbox?unread=1")).html).not.toContain("Search with AI");
		expect((await page(cookie, "/v/inbox?q=parcel")).html).toContain('class="ai-row"');
		expect((await page(cookie, "/v/inbox?q=zebra")).html).toContain('class="ai-start"');
		expect((await page(cookie, "/v/spam?q=zebra")).html).not.toContain("Search with AI");
	});

	it("renders the AI results without a script, escaped, with highlights", async () => {
		const { cookie, person } = await mailbox();
		await ai("/reset", {});
		await ai("/script", [
			{ toolCalls: [{ name: "search", arguments: { keywords: ["hello"] } }] },
			{ toolCalls: [{ name: "show_results", arguments: { results: ["m1"] } }] },
			{ toolCalls: [{ name: "done", arguments: { results: [{ ref: "m1", preview: "A <hello> from them", highlights: ["hello"] }], note: "<i>n</i>" } }] },
		]);
		const { status, body } = await search(cookie, { view: "inbox", q: "greeting" });
		expect(status).toBe(200);
		expect(body).toContain("AI results");
		expect(body).toContain("A &lt;<mark>hello</mark>&gt; from them");
		expect(body).toContain("&lt;i&gt;n&lt;/i&gt;");
		expect(body).toContain('aria-label="Preview written by AI"');
		expect(body).toContain(`href="${person}?q=greeting&amp;ai=1"`);
		expect(body).toContain('href="/v/inbox?q=greeting" data-normal');
	});

	it("streams progress and then the rendered results to the script", async () => {
		const { cookie } = await mailbox();
		await ai("/reset", {});
		const { type, body } = await search(cookie, { view: "inbox", q: "parcel" }, "application/x-ndjson");
		expect(type).toContain("application/x-ndjson");
		const lines = body.split("\n").filter(Boolean).map((l) => JSON.parse(l));
		expect(lines[0]).toEqual({ type: "progress", step: 1, text: "Searching “parcel”" });
		expect(lines.at(-1)).toMatchObject({ type: "page", ok: true });
		expect(lines.at(-1).html).toContain("Your <mark>parcel</mark> is ready");
	});

	it("streams rows as they are found, with the page to keep if it ends there", async () => {
		const { cookie } = await mailbox();
		await ai("/reset", {});
		await ai("/script", [
			{ toolCalls: [{ name: "search", arguments: { keywords: ["parcel"] } }] },
			{ toolCalls: [{ name: "show_results", arguments: { results: ["m1"] } }, { name: "search", arguments: { keywords: ["zzz"] } }] },
			{ toolCalls: [{ name: "done", arguments: {} }] },
		]);
		const { body } = await search(cookie, { view: "inbox", q: "parcel" }, "application/x-ndjson");
		const lines = body.split("\n").filter(Boolean).map((l) => JSON.parse(l));
		expect(lines.map((l) => l.type)).toEqual(["progress", "progress", "found", "page"]);
		expect(lines[2].rows).toMatch(/^<a class="row/);
		expect(lines[2].html).toContain("there may be more");
	});

	for (const accept of ["text/html", "application/x-ndjson"])
		it(`asks the model nothing more once the person has left (${accept})`, async () => {
			const { cookie } = await mailbox();
			const leave = new AbortController();
			let turns = 0;
			// A model that would keep searching for as long as it is asked.
			const AI = {
				step: async () => {
					if (++turns === 2) leave.abort();
					return { text: "", toolCalls: [{ id: `t${turns}`, name: "search", arguments: JSON.stringify({ keywords: [`word${turns}`] }) }] };
				},
			};
			const ctx = createExecutionContext();
			const res = await web.request(
				`${BASE}/search/agent`,
				{
					method: "POST",
					headers: { cookie, origin: BASE, accept, "content-type": "application/x-www-form-urlencoded" },
					body: "view=inbox&q=parcel",
					signal: leave.signal,
				},
				{ ...env, AI },
				ctx,
			);
			await res.text();
			await waitOnExecutionContext(ctx);
			expect(turns).toBe(2);
		});

	it("stops when a browser without a script closes the page it is receiving", async () => {
		const { cookie } = await mailbox();
		await ai("/reset", {});
		await ai("/script", Array.from({ length: 8 }, (_, i) => ({ toolCalls: [{ name: "search", arguments: { keywords: [`w${i}`] } }], delayMs: 300 })));
		const res = await web.request(
			`${BASE}/search/agent`,
			{ method: "POST", headers: { cookie, origin: BASE, "content-type": "application/x-www-form-urlencoded" }, body: "view=inbox&q=parcel" },
			env,
			createExecutionContext(),
		);
		const reader = res.body!.getReader();
		expect(new TextDecoder().decode((await reader.read()).value)).toContain('class="ai-wait spinner"');
		await new Promise((r) => setTimeout(r, 500));
		await reader.cancel();
		const turns = async () => ((await (await ai("/steps")).json()) as unknown[]).length;
		const left = await turns();
		await new Promise((r) => setTimeout(r, 1000));
		expect(await turns()).toBeLessThanOrEqual(left + 1);
	});

	it("says what went wrong, and offers to try again", async () => {
		const { cookie } = await mailbox();
		await ai("/reset", {});
		await ai("/script", [{ error: "ai_unavailable", status: 502 }]);
		const { body } = await search(cookie, { view: "inbox", q: "parcel" });
		expect(body).toContain("The AI isn&#39;t answering right now");
		expect(body).toContain("Try again");
	});

	it("refuses a cross-site start", async () => {
		const { cookie } = await mailbox();
		const res = await SELF.fetch(`${BASE}/search/agent`, {
			method: "POST",
			headers: { cookie, origin: "https://evil.example", "content-type": "application/x-www-form-urlencoded" },
			body: "q=x",
		});
		expect(res.status).toBe(403);
	});
});
