// A small app made of the page parts, and what every such app relies on.
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { secureHeaders } from "hono/secure-headers";
import { describe, expect, it } from "vitest";
import { ACCENTS } from "../src";
import { Area, backTo, Button, ChipChoice, Choice, CONTENT_SECURITY_POLICY, Copyable, Disc, errorText, Form, formHandler, isZone, Line, lineOf, linksOf, Options, PickGroup, PickItem, PickList, Pictures, SelectionAction, SelectionBar, show, ShowAgain, textOf, Toggle, UI_PATH, webUi, type AnyCtx, type Frame } from "../src/pages";

const ui = webUi({ name: "Coco Test", accent: ACCENTS.green, mark: "file", favicon: "/favicon.png", icon: "/icon.png" });

const frame: Frame = {
	sections: [
		{ id: "home", label: "Home", href: "/", icon: "today", count: 3 },
		{ id: "more", label: "More", href: "/more", icon: "sliders", parts: [{ id: "settings", label: "Settings", href: "/more/settings", icon: "settings" }] },
	],
	main: { href: "/new", label: "Add a thing", icon: "plus" },
	search: { action: "/", label: "Search things" },
	account: { name: "robin", links: [], logout: "/logout" },
};

const app = new Hono<{ Bindings: object }>();
app.use(secureHeaders({ contentSecurityPolicy: CONTENT_SECURITY_POLICY }));
app.get(UI_PATH, ui.serve);

const home = (c: AnyCtx) =>
	show(
		c,
		ui,
		{ title: "Home", path: "/", section: "home", main: true },
		<>
			<PickList>
				<PickItem id="one" href="/one" title={c.req.query("title") ?? "One"} about="Number one" />
			</PickList>
			<SelectionBar action="/change" back="/" all="/?all=1" clear="/">
				<SelectionAction icon="check" label="Done" name="to" value="done" />
			</SelectionBar>
			{!c.req.query("gone") && (
				<Form action="/save">
					<Line name="name" label="Name" value="Saved name" />
					<Area name="text" label="Text" value="Saved text" />
					<Options name="rights" label="Rights" value={["read"]} many options={[{ id: "read", label: "Read" }, { id: "write", label: "Write" }]} />
					<Button kind="primary">Save</Button>
				</Form>
			)}
			<Copyable text="Copy me" />
		</>,
		frame,
	);
app.get("/", home);

app.post(
	"/save",
	formHandler(async (_c, form) => {
		if (!textOf(form, "name")) throw new HttpError(400, "firstName must be given");
		return { to: "/", says: `Saved ${textOf(form, "name")}`, button: { label: "Undo", action: "/undo", fields: { ids: "1" } } };
	}, home),
);
app.post(
	"/refuse",
	formHandler(async () => {
		throw new HttpError(409, "somebody was faster");
	}),
);
app.get("/back", (c) => c.text(backTo(c.req.query("to"), "/safe")));

const BASE = "https://test.example";
const get = async (path: string, headers: Record<string, string> = {}) => app.request(`${BASE}${path}`, { headers, redirect: "manual" });
const html = async (path: string) => (await get(path)).text();
const post = async (path: string, form: Record<string, string> | [string, string][]) => app.request(`${BASE}${path}`, { method: "POST", body: new URLSearchParams(form), redirect: "manual" });
const cookieOf = (res: Response) => res.headers.getSetCookie().find((c) => c.startsWith("note="))!.split(";")[0];

describe("the shared files", () => {
	it("are served with an address that changes with them, and kept only under that one", async () => {
		const page = await html("/");
		const address = /href="(\/ui\/[^"]+\/coco\.css)"/.exec(page)![1];
		const css = await get(address);
		expect(css.headers.get("content-type")).toContain("text/css");
		expect(css.headers.get("cache-control")).toContain("immutable");
		const text = await css.text();
		expect(text).toContain("--accent:#566020");
		expect(text).toContain("prefers-color-scheme:dark");
		for (const [file, type] of [["coco.js", "text/javascript"]]) {
			const res = await get(address.replace("coco.css", file));
			expect(res.headers.get("content-type")).toContain(type);
			expect((await res.arrayBuffer()).byteLength).toBeGreaterThan(500);
		}
		const old = await get("/ui/old/coco.css");
		expect(old.status).toBe(200);
		expect(old.headers.get("cache-control")).toBe("no-cache");
		for (const path of ["/ui/old/nothing.css", "/ui/old/constructor"]) expect((await get(path)).status).toBe(404);
	});

	it("are all a page needs under the strict policy", async () => {
		const res = await get("/");
		expect(res.headers.get("content-security-policy")).not.toMatch(/unsafe|https?:|data:/);
		const page = await res.text();
		expect(page).not.toMatch(/ style="| on\w+="|<style|<script(?! src="\/ui\/)/);
		// Nothing but the two fonts, which lie beside the stylesheet.
		const fonts = (await (await get("/ui/x/coco.css")).text()).match(/url\([^)]*\)/g);
		expect(fonts).toEqual(["url(inter.woff2)", "url(newsreader.woff2)"]);
		for (const font of fonts!) expect((await get(`/ui/x/${font.slice(4, -1)}`)).headers.get("content-type")).toBe("font/woff2");
	});
});

describe("the stylesheet", () => {
	const css = async () => (await get("/ui/x/coco.css")).text();
	/** The declarations of every rule that has exactly this selector. */
	const rules = (text: string, selector: string) =>
		[...text.replace(/\/\*[\s\S]*?\*\//g, "").matchAll(/(?<=[{}]|^)\s*([^{}@]+?)\s*\{([^{}]*)\}/g)].filter((m) => m[1] === selector).map((m) => m[2]);

	it("gives everything that is tapped 48 pixels", async () => {
		const text = await css();
		const field = 'input:not([type="checkbox"], [type="radio"], [type="hidden"]),\ntextarea,\nselect';
		for (const [selector, property] of [[".button", "min-height"], [".find", "height"], [field, "min-height"]]) expect(rules(text, selector).join(), selector).toContain(`${property}: 3rem;`);
	});

	it("draws every button that isn't the main one with a quiet outline", async () => {
		const [button] = rules(await css(), ".button");
		expect(button).toContain("border: 1px solid var(--border)");
		expect(button).toContain("color: var(--ink)");
	});

	it("keeps pills visible on a ticked card, and leaves no gap under its title", async () => {
		const text = await css();
		expect(rules(text, ".pick-item:has(:checked)").join()).toContain("color-mix(in srgb, var(--selected) 55%, var(--surface))");
		expect(rules(text, ".pick-item time").join()).toContain("grid-row: 1 / span 2");
	});
});

describe("a page", () => {
	it("has its frame, with the open section marked in the sidebar and the tabs", async () => {
		const page = await html("/");
		expect(page).toContain("<title>Home · Coco Test</title>");
		expect(page).toContain("<h1>Home</h1>");
		expect(page.match(/href="\/" aria-current="page"/g)).toHaveLength(2);
		expect(page).toContain('href="/more/settings"');
		expect(page).toContain('aria-label="Add a thing"');
	});

	it("shows hostile text as text", async () => {
		const page = await html(`/?title=${encodeURIComponent('<img src=x onerror=alert(1)>"')}`);
		expect(page).toContain("&lt;img src=x");
		expect(page).not.toContain("<img src=x");
	});

});

describe("a form", () => {
	it("says what was done on the next page, once, with a way to take it back", async () => {
		const res = await post("/save", { name: "Robin" });
		expect(res.status).toBe(303);
		const next = await get("/", { cookie: cookieOf(res) });
		expect(next.headers.getSetCookie().some((c) => c.startsWith("note=;"))).toBe(true);
		const page = await next.text();
		expect(page).toContain("Saved Robin");
		expect(page).toContain('data-saved="/save"');
		expect(page).toMatch(/<form method="post" action="\/undo"><input type="hidden" name="ids" value="1"/);
		expect(await html("/")).not.toContain("toast");
	});

	it("keeps everything typed when it is refused", async () => {
		const res = await post("/save", [["name", ""], ["text", 'My "words"\r\n</textarea>'], ["rights", "write"]]);
		expect(res.status).toBe(400);
		const page = await res.text();
		expect(page).toContain("First name must be given");
		expect(page).toContain("My &quot;words&quot;");
		expect(page).toContain("&lt;/textarea&gt;");
		expect(page).not.toContain("Saved name");
		expect(/<input[^>]*value="write"[^>]*>/.exec(page)![0]).toContain("checked");
		expect(/<input[^>]*value="read"[^>]*>/.exec(page)![0]).not.toContain("checked");
	});

	it("shows the text when it is no longer on the page", async () => {
		expect(await (await post("/save?gone=1", { name: "", text: "An hour of work" })).text()).toContain("An hour of work");
	});

	it("goes back to its button when it has no page of its own, never to another site", async () => {
		const res = await post("/refuse", { back: "/?from=here" });
		expect(res.headers.get("location")).toBe("/?from=here");
		expect(await (await get("/", { cookie: cookieOf(res) })).text()).toContain("Somebody was faster");
		for (const to of ["https://evil.example", "//evil.example", "/\\evil.example", "javascript:alert(1)", ""]) expect(await html(`/back?to=${encodeURIComponent(to)}`)).toBe("/safe");
		expect(await html("/back?to=/jobs%3Fq%3Da")).toBe("/jobs?q=a");
	});
});

describe("choosing", () => {
	it("shows what only one answer needs, chooses pictures, and draws without inline styles", async () => {
		const page = String(
			<>
				<Choice name="kind" label="Kind" value="other" options={[["pill", "Pill"], ["other", "Other"]]} inside={{ of: "other", fields: <Line name="unit" label="Unit" /> }} />
				<Options name="how" label="How" value={["a"]} options={[{ id: "a", label: "A", inside: <Line name="often" label="How often" /> }, { id: "b", label: "B" }]} />
				<Pictures name="icon" label="Icon" value="☀️" options={["☀️", "🌙"].map((id) => ({ id, label: id, picture: <Disc color="#3a7bd5">{id}</Disc> }))} />
			</>,
		);
		expect(page).toMatch(/<option value="other" selected="" data-inside="">/);
		expect(page.match(/<div class="inside">/g)).toHaveLength(2);
		expect(/<input[^>]*value="☀️"[^>]*>/.exec(page)![0]).toContain("checked");
		expect(page).toContain('fill="#3a7bd5"');
		expect(page).not.toContain("style=");
	});
});

describe("reading", () => {
	it("understands links, zones and the names of fields", () => {
		const form = new FormData();
		for (const [label, url] of [["Site", "robin.example.com"], ["Gone", " "]]) {
			form.append("linkLabel", label);
			form.append("linkUrl", url);
		}
		expect(linksOf(form)).toEqual([{ label: "Site", url: "https://robin.example.com" }]);
		expect([isZone("Asia/Tehran"), isZone("Nowhere/At all")]).toEqual([true, false]);
		expect(errorText("startYear must be a year")).toBe("Start year must be a year");
		expect(errorText("url must be shorter")).toBe("Link must be shorter");
	});
});

describe("settings, stars and forms that grow", () => {
	const page = (c: AnyCtx) =>
		show(
			c,
			ui,
			{ title: "Two", path: "/two" },
			<>
				<PickGroup title="Today">
					<PickItem id="a" href="/a" title="A" about="A" start={<Toggle action="/a/star" icon="star" name="Star A" on fields={(on) => ({ starred: on ? "1" : "" })} />} />
				</PickGroup>
				<Form action="/two" saves>
					<Line name="name" label="Name" value="Old" wraps />
					<Choice name="month" label="Month" value="b" options={[["", "Choose"], { group: "Second", options: [["b", "Bee"]] }]} />
					<ChipChoice name="hours" label="Hours" many value={["8"]} options={[["8", "08:00"], ["9", "09:00"]]} />
				</Form>
			</>,
		);
	const two = new Hono<{ Bindings: object }>();
	two.get("/two", page);
	two.post(
		"/two",
		formHandler(async (_c, form) => {
			if (form.has("more")) {
				form.set("name", "Grown");
				throw new ShowAgain(form);
			}
			if (!lineOf(form, "name")) throw new HttpError(400, "name is missing");
			return { to: "/two", says: lineOf(form, "name") };
		}, page),
	);
	const post = (body: string, headers = {}) => two.request("/two", { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded", ...headers }, body });
	const script = { accept: "application/json" };

	it("a toggle asks for the opposite of what is", async () => {
		const html = await (await two.request("/two")).text();
		expect(html).toMatch(/aria-pressed="true"/);
		expect(html).toContain('<input type="hidden" name="starred" value=""');
		expect(html).toContain('<optgroup label="Second"><option value="b" selected="">');
		expect(html).toMatch(/value="8" checked/);
	});

	it("tells the script how it went instead of answering a page", async () => {
		const saved = await post("name=%20New%0Aname", script);
		expect([saved.status, saved.headers.get("set-cookie")]).toEqual([204, null]);
		const refused = await post("name=", script);
		expect([refused.status, await refused.json()]).toEqual([400, { error: "Name is missing" }]);
	});

	it("shows a form again with other values and no error", async () => {
		const res = await post("name=x&more=1&hours=9");
		const html = await res.text();
		expect(res.status).toBe(200);
		expect(html).toContain(">Grown</textarea>");
		expect(html).toMatch(/value="9" checked/);
		expect(html).not.toMatch(/value="8" checked/);
		expect(html).not.toContain('role="alert"');
	});
});
