import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { ACCENTS, AppShell, Avatar, ListRow, SignInPage, Time, webAssets } from "../src";
import { script } from "../src/client";
import { ICONS } from "../src/icons";
import { PARROT } from "../src/parrot";
import { palette, tintOf, TINT_COUNT } from "../src/theme";

/** WCAG contrast ratio of two colours. */
function contrast(a: string, b: string): number {
	const lum = (hex: string) => {
		const [r, g, bl] = [1, 3, 5].map((i) => {
			const v = parseInt(hex.slice(i, i + 2), 16) / 255;
			return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
		});
		return 0.2126 * r + 0.7152 * g + 0.0722 * bl;
	};
	const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p);
	return (x + 0.05) / (y + 0.05);
}

describe("colours", () => {
	for (const [name, accent] of Object.entries(ACCENTS))
		for (const [mode, look] of [["light", "blocks"], ["dark", "blocks"], ["light", "paper"], ["dark", "paper"]] as const)
			it(`${name} is readable in ${mode} mode on ${look}`, () => {
				const c = palette(accent, mode, look);
				const pairs = [
					...["ink", "muted", "danger", "on-selected"].flatMap((fg) => ["page", "surface", "sunken"].map((bg) => [fg, bg])),
					...["ink", "muted", "on-selected"].map((fg) => [fg, "selected"]),
					["danger", "danger-tint"],
					["on-avatar", "avatar"],
					["ink", "strip"],
					["ink", "bar"],
					["accent", "page"],
					["accent", "surface"],
					["on-fill", "fill"],
					["on-fill", "fill-hover"],
					...Array.from({ length: TINT_COUNT }, (_, i) => [`on-tint-${i}`, `tint-${i}`]),
				];
				for (const [fg, bg] of pairs) expect(contrast(c[fg], c[bg]), `${fg} on ${bg}`).toBeGreaterThanOrEqual(4.5);
			});

	// The same names and numbers as in Android's TokensTest.
	it("gives a name the tint it has on the phone", () => {
		expect(["Mia Thompson", "Irancell", "علی رضایی", "Work 🦜"].map(tintOf)).toEqual([7, 0, 3, 5]);
	});

	it("gives a name the same tint every time, whatever its case", () => {
		expect(tintOf("Mia Thompson")).toBe(tintOf(" mia thompson "));
		expect(new Set(["Project", "Client", "Design", "Operations", "Mum", "علی"].map(tintOf)).size).toBeGreaterThan(2);
	});
});

describe("files", () => {
	it("serves the fonts with the paper look only", async () => {
		const res = await webAssets(ACCENTS.red, "chat", "paper").request("/newsreader.woff2");
		expect(res.headers.get("content-type")).toBe("font/woff2");
		expect(new TextDecoder().decode((await res.arrayBuffer()).slice(0, 4))).toBe("wOF2");
		expect((await webAssets(ACCENTS.blue, "key").request("/newsreader.woff2")).status).toBe(404);
	});

	it("carries the parrot of design/", () => {
		expect(PARROT.trim()).toBe(readFileSync(new URL("../../../design/parrot.svg", import.meta.url), "utf8").trim());
	});

	it("serves the stylesheet in the app's accent, and revalidates it", async () => {
		const app = webAssets(ACCENTS.blue, "key");
		const css = await app.request("/coco.css");
		expect(css.headers.get("content-type")).toContain("text/css");
		const text = await css.text();
		expect(text).toContain("--accent:#35606A");
		expect(text.split("{").length).toBe(text.split("}").length);
		const again = await app.request("/coco.css", { headers: { "if-none-match": css.headers.get("etag")! } });
		expect(again.status).toBe(304);
	});

	it("serves a script that parses", () => {
		expect(() => new Function(script)).not.toThrow();
	});

	it("tints a name in the browser as on the server", () => {
		const browser = new Function(`${script.slice(script.indexOf("function tint("), script.indexOf("/** Initials"))}return tint;`)() as typeof tintOf;
		for (const name of ["Mia Thompson", " irancell ", "علی رضایی", "Work 🦜", ""]) expect(browser(name)).toBe(tintOf(name));
	});

	it("draws icons inside their grid", () => {
		for (const paths of Object.values(ICONS)) for (const d of paths) expect(d).toMatch(/^M[\d\s.,a-zA-Z-]+$/);
	});
});

describe("components", () => {
	const html = (node: unknown) => String(node);

	it("escapes what people write", () => {
		expect(html(<ListRow href="/c" name="<b>x</b>" time={0} text="<script>alert(1)</script>" />)).not.toMatch(/<script|<b>x/);
	});

	it("shows initials, and a person for numbers", () => {
		expect(html(<Avatar name="Mia Thompson" />)).toContain("MT");
		expect(html(<Avatar name="Google" />)).toContain(">G<");
		expect(html(<Avatar name="+1 555 0100" />)).toContain("<svg");
	});

	it("puts an unread count in words for screen readers", () => {
		const row = html(<ListRow href="/c" name="A" time={0} unread={120} text="hi" />);
		expect(row).toContain('aria-label="120 unread"');
		expect(row).toContain("99+");
	});

	it("marks the open section, and closes off the page behind a dialog", () => {
		const shell = (dialog?: string) =>
			html(
				<AppShell app="Coco" mark="mail" account={{ name: "a", menu: "" }} dialog={dialog} nav={[{ items: [{ href: "/x", label: "X", icon: "inbox", active: true, count: 0 }] }]}>
					page
				</AppShell>,
			);
		expect(shell()).toContain('aria-current="page"');
		expect(shell()).not.toContain("inert");
		expect(shell()).not.toContain('class="count"');
		expect(shell("dialog")).toContain("inert");
	});

	it("repeats the sidebar's button in the top bar, for widths that fold the sidebar away", () => {
		const page = html(
			<AppShell app="Coco" mark="mail" account={{ name: "a", menu: "" }} action={{ href: "/new", label: "New", icon: "edit" }} nav={[]}>
				page
			</AppShell>,
		);
		expect(page).toContain('class="btn primary top-action" href="/new"');
	});

	it("needs no inline style or script, so pages can forbid them", () => {
		const page = html(<SignInPage app="Coco" mark="mail" icon="/favicon.png" error="Wrong" />) + html(<Time ms={0} />);
		expect(page).not.toMatch(/style=|<style|<script(?! src=)|\son\w+=/);
	});
});
