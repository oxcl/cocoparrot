// The web app's files: its pages with their policy, the suite's stylesheet and script in mail's orange, and the shared
// modules public/ links to (translation from packages/ai-sdk/web, calendars from packages/calendar/web).
import { SELF } from "cloudflare:test";
import { describe, expect, it } from "vitest";

describe("the shared translation files", () => {
	for (const [file, type, content] of [["translate.js", "javascript", "export class DocumentTranslation"], ["translate.css", "css", ".coco-tr-bar"]]) {
		it(`serves ${file}`, async () => {
			const r = await SELF.fetch(`https://mail.cocoparrot.com/translate/${file}`);
			expect(r.status).toBe(200);
			expect(r.headers.get("content-type")).toContain(type);
			expect(await r.text()).toContain(content);
		});
	}
});

describe("the pages", () => {
	const get = (path: string) => SELF.fetch(`https://mail.cocoparrot.com${path}`);

	it("serves the page under a policy that runs only its own files", async () => {
		for (const path of ["/", "/login.html"]) {
			const r = await get(path);
			expect(r.status, path).toBe(200);
			expect(r.headers.get("content-security-policy")).toContain("script-src 'self';");
			const html = await r.text();
			expect(html).toContain("/coco.css");
			// Nothing inline: the policy would refuse it.
			expect(html).not.toMatch(/<script(?![^>]*\ssrc=)|<style|\sstyle=|\son\w+=/);
		}
	});

	it("serves the suite's files in mail's orange", async () => {
		expect(await (await get("/coco.css")).text()).toContain("--accent:#9A4A08");
		expect((await get("/coco.js")).headers.get("content-type")).toContain("javascript");
		expect((await get("/parrot.svg")).headers.get("content-type")).toContain("svg");
	});

	it("serves every module the pages import", async () => {
		const seen = new Set<string>();
		const load = async (path: string): Promise<void> => {
			if (seen.has(path)) return;
			seen.add(path);
			const r = await get(path);
			expect(r.headers.get("content-type"), path).toContain("javascript");
			for (const [, next] of (await r.text()).matchAll(/^import[^"\n]*"([^"]+)";/gm)) await load(new URL(next, `https://x${path}`).pathname);
		};
		await load("/app.js");
		await load("/login.js");
		expect([...seen]).toEqual(expect.arrayContaining(["/reader.js", "/calendar.js", "/translate/translate.js"]));
	});
});
