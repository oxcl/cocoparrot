import { describe, expect, it } from "vitest";
import { cvContent } from "../src/cv/content";
import { renderCv } from "../src/cv/pdf";
import { SECTIONS, type Selection } from "../src/cv/selection";
import type { Basics } from "../src/profile/basics";
import type { Bullet } from "../src/profile/bullets";
import type { Entry } from "../src/profile/entries";
import { readPdf } from "./pdf";

const BASICS: Basics = {
	name: "Mika Beispiel",
	email: "mika@example.com",
	phone: "+49 30 123 45",
	location: "Berlin",
	links: [{ label: "GitHub", url: "https://www.github.com/mika-example/" }],
	visa: "SECRET visa",
	earliestStart: "SECRET start",
	intros: [
		{ id: "i1", label: "SECRET label", text: "Ships whole products.\n\nLikes small teams." },
		{ id: "i2", label: "", text: "SECRET other intro" },
	],
	skillGroups: [
		{ id: "g1", name: "Languages", items: [{ id: "s1", name: "Kotlin", icon: "SECRET" }, { id: "s2", name: "C/C++" }, { id: "s3", name: "SECRET skill" }] },
		{ id: "g2", name: "Other", items: [{ id: "s4", name: "Git" }] },
	],
	languages: [
		{ id: "l1", language: "German", level: "B2" },
		{ id: "l2", language: "Armenian", level: "native" },
	],
};
const entry = (id: string, type: Entry["type"], data: Record<string, unknown>, onCv = true): Entry => ({ id, type, onCv, data, createdAt: 1, updatedAt: 1 });
const bullet = (id: string, entryId: string, text: string, author: Bullet["author"] = "owner"): Bullet => ({ id, entryId, text, author, draft: "SECRET draft", sources: [], skills: ["SECRET skill"], angle: "SECRET angle", createdAt: 1, updatedAt: 1 });

const ENTRIES = [
	entry("job", "job", { title: "Engineer", organization: "Muster GmbH", about: "Makes trams", location: "Leipzig", start: "2023-03", end: null, weeklyHours: 20, reference: "SECRET person" }),
	entry("project", "project", { title: "Maps", status: "in_progress", summary: "A **map**{hl} for\nthe **woods**.", note: "~16 stars", tags: ["SECRET tag"], links: [{ label: "", url: "https://example.com/maps" }], users: "SECRET users" }),
	entry("study", "education", { degree: "BSc", field: "Computer Science", school: "Example University", location: "Leipzig", start: "2020", end: "2024-06", notes: "While working.", coursework: ["Databases", "Networks"], certificate: "expected" }),
	entry("text", "writing", { title: "On caches", link: "https://example.com/caches", date: "2025-09-30" }),
	entry("hidden", "job", { title: "SECRET job", organization: "SECRET GmbH" }, false),
];
const BULLETS = [
	bullet("b1", "job", "- Built the **sync engine**{ul}\nof the app."),
	bullet("b2", "job", "SECRET draft bullet", "ai"),
	bullet("b3", "project", "Maps without a network."),
	bullet("b4", "hidden", "SECRET bullet"),
];
const all = ENTRIES.map((e) => ({ id: e.id, bullets: BULLETS.filter((b) => b.entryId === e.id).map((b) => b.id) }));
const profile = { basics: BASICS, entries: ENTRIES, bullets: BULLETS };
const SITE = { email: "jh-desk@example.com", website: "https://mika.example.com/jh-desk" };
const FULL: Selection = { headline: "App Developer", introId: "i1", sections: [...SECTIONS], entries: all, skillGroups: [{ id: "g2", name: "Tools", items: ["s4", "gone"] }, { id: "g1", items: ["s2", "s1"] }] };
const select = (over: Partial<Selection>): Selection => ({ headline: "", introId: null, sections: [], entries: [], skillGroups: [], ...over });
const draw = async (content: Parameters<typeof renderCv>[0]) => {
	const r = await renderCv(content);
	if ("problem" in r) throw new Error(r.problem);
	return { file: r.file, ...(await readPdf(r.file)) };
};

describe("what stands on a CV", () => {
	it("is what the owner wrote and wants there, in reading order, with links that work", async () => {
		const { text, pages, links, raw } = await draw(cvContent(FULL, profile, SITE, 1_790_000_000_000));
		expect(pages).toBe(1);
		expect(text.replaceAll("\n", " ").replace(/\s+/g, " ")).toBe(
			"Mika Beispiel App Developer Berlin · jh-desk@example.com · +49 30 123 45 · github.com/mika-example · mika.example.com/jh-desk Ships whole products. Likes small teams. " +
				"Experience Engineer Mar 2023 – present Muster GmbH · Makes trams · Leipzig · 20 hours a week • Built the sync engine of the app. " +
				"Projects Maps in progress ~16 stars · example.com/maps A map for the woods. • Maps without a network. " +
				"Education BSc, Computer Science 2020 – Jun 2024 Example University · Leipzig · certificate expected While working. Coursework: Databases, Networks " +
				"Writing On caches 30 Sep 2025 example.com/caches Skills Tools Git Languages C/C++, Kotlin Languages German (upper intermediate, B2) · Armenian (native)",
		);
		expect(links).toEqual(["mailto:jh-desk@example.com", "tel:+493012345", "https://www.github.com/mika-example/", "https://mika.example.com/jh-desk", "https://example.com/maps", "https://example.com/caches"]);
		expect(raw).not.toContain("SECRET");
	});

	it("follows the selection: its sections, entries and bullets in their order", () => {
		const parts = (over: Partial<Selection>) => cvContent(select(over), profile, SITE, 1).parts;
		const entries = [{ id: "text", bullets: [] }, { id: "job", bullets: ["b3", "b2", "b1", "gone"] }, { id: "hidden", bullets: ["b4"] }, { id: "gone", bullets: [] }];
		expect(parts({ sections: ["languages", "writing", "experience", "skills"], entries }).map((p) => [p.title, p.entries?.map((e) => e.bullets)])).toEqual([["Languages", undefined], ["Writing", [[]]], ["Experience", [["Built the sync engine of the app."]]]]);
		// What is chosen is shown, also when the order forgot it; an intro in the middle needs a heading.
		expect(parts({ entries, introId: "i1", skillGroups: FULL.skillGroups }).map((p) => p.title)).toEqual(["", "Writing", "Experience", "Skills"]);
		expect(parts({ entries, introId: "i1", sections: ["writing", "intro"] }).map((p) => p.title)).toEqual(["Writing", "About", "Experience"]);
		const [job, study] = parts({ entries: [{ id: "job", title: "Full-stack engineer", bullets: [] }, { id: "study", title: "Bachelor", bullets: [], coursework: ["Networks"] }] }).map((p) => p.entries![0]);
		expect([job.title, study.title, study.text]).toEqual(["Full-stack engineer", "Bachelor", ["While working.", "Coursework: Networks"]]);
	});

	it("says dates as far as they are known", () => {
		const dates = (type: Entry["type"], data: Record<string, unknown>) => cvContent(select({ entries: [{ id: "x", bullets: [] }] }), { ...profile, entries: [entry("x", type, data)] }, SITE, 1).parts[0].entries![0].dates;
		expect(dates("job", { organization: "A", start: "2023-03", end: "2024-01" })).toBe("Mar 2023 – Jan 2024");
		expect(dates("job", { organization: "A", start: "2023-03", end: "2023-03" })).toBe("Mar 2023");
		expect(dates("job", { organization: "A", end: null })).toBe("");
		expect(dates("education", { degree: "A", start: "2024" })).toBe("since 2024");
		expect(dates("education", { degree: "A", end: "2024" })).toBe("2024");
	});
});

describe("the file", () => {
	const ENOUGH = { title: "Projects", entries: [{ title: "T", dates: "", about: [], text: [], bullets: [] }] };
	const long = (count: number, lines: number) => ({
		...cvContent(select({}), profile, SITE, 1),
		parts: ["Experience", "Projects"].map((title) => ({
			title,
			entries: Array.from({ length: count }, (_, i) => ({ title: `${title} entry ${i}`, dates: "Jan 2020 – May 2021", about: [{ text: "Somewhere" }], text: [], bullets: Array.from({ length: (i % 4) + 1 }, (_, b) => `Start${i}x${b} ${"word ".repeat(lines * 17)}`.trim()) })),
		})),
	});

	it("goes on over the pages without a heading, an entry or a single line left alone at the foot", async () => {
		for (const [count, lines] of [[6, 2], [7, 3], [9, 1], [5, 4]]) {
			const { printed, pages } = await draw(long(count, lines));
			expect(pages).toBeGreaterThan(1);
			for (let page = 0; page < pages; page++) {
				const own = printed.filter((p) => p.page === page);
				expect(own.at(-1)!.text).toBe(`Mika Beispiel, page ${page + 1} of ${pages}`);
				const body = own.slice(0, -1);
				expect(Math.min(...body.map((p) => p.y))).toBeGreaterThan(50);
				if (page === pages - 1) continue;
				// Never the first line of a paragraph alone, a title, the place under it, or a heading.
				const last = body.at(-1)!.text;
				expect(last).toMatch(lines === 1 ? /word$/ : /^word/);
				// Nor the last line of a paragraph alone at the top.
				const next = printed.filter((p) => p.page === page + 1);
				if (next[0].text.startsWith("word")) expect(next[1].text).toMatch(/^word/);
			}
		}
	});

	it("isn't a page longer for a few lines", async () => {
		const pages = async (bullets: number) =>
			(await draw({ ...long(0, 0), parts: [{ title: "Experience", entries: [{ title: "T", dates: "", about: [], text: [], bullets: Array.from({ length: bullets }, () => "One line.") }] }] })).pages;
		const counts = await Promise.all(Array.from({ length: 16 }, (_, i) => pages(34 + i)));
		expect(counts[0]).toBe(1);
		expect(counts.at(-1)).toBe(2);
	});

	it("is the same file for the same CV", async () => {
		const content = cvContent(FULL, profile, SITE, 1_790_000_000_000);
		expect((await draw(content)).file).toEqual((await draw(content)).file);
	});

	it("has Latin with diacritics, Greek, Cyrillic and Armenian, as they were typed", async () => {
		const words = "Żółć čeština Türkçe ığüşöç Tiếng Việt office fluffy €5 → ≥ „so“ Σχεδιασμός Αθήνα Разработчик Київ Երևանից։ և";
		const { text } = await draw({ ...long(0, 0), name: "Արմեն Օրինակյան", parts: [{ title: "", paragraphs: [words] }, ENOUGH] });
		expect(text).toContain("Արմեն Օրինակյան");
		expect(text.replaceAll("\n", " ")).toContain(words);
	});

	it("breaks an address that is wider than the page, and loses nothing of it", async () => {
		const address = `example.com/${"abcdefghij/".repeat(20)}end`;
		const { text } = await draw({ ...long(0, 0), contact: [{ text: "Berlin" }, { text: address, url: `https://${address}` }], parts: [ENOUGH] });
		expect(text.replaceAll("\n", "")).toContain(address);
	});

	it("isn't made when a character is missing in the font, and says which and where", async () => {
		const r = await renderCv({ ...long(0, 0), parts: [{ title: "", paragraphs: ["Worked in 漢字 and 🎉"] }, ENOUGH] });
		expect(r).toEqual({ problem: "The font of the CV has no character for “漢” (U+6F22, in “Worked in 漢字 and 🎉”), “字” (U+5B57, in “Worked in 漢字 and 🎉”), “🎉” (U+1F389, in “Worked in 漢字 and 🎉”). Write it another way" });
	});
});
