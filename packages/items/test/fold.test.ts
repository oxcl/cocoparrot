import { describe, expect, it } from "vitest";
import { normalize, parse, SQL_FOLDS, sqlFold } from "../src";

describe("normalize", () => {
	it("drops harakat and folds compatibility forms", () => {
		expect(normalize("كُتُب")).toBe("کتب");
		expect(normalize("ﬁle Ｆｕｌｌ")).toBe("file full");
		expect(normalize("کد ۱۲۳۴ و ٥٦")).toBe("کد 1234 و 56");
	});
});

describe("parse without folding (for a provider's own search)", () => {
	it("keeps the words as typed, filters still work", () => {
		expect(parse('Café  "Two  Words" from:Bob IS:UNREAD +1 (555) tier:x', ["tier"], { fold: false })).toEqual({
			terms: ["Café", "Two Words", "+1", "(555)"],
			from: ["Bob"],
			to: [],
			with: [],
			in: [],
			unread: true,
			sent: false,
			received: false,
			after: null,
			before: null,
			extra: { tier: ["x"] },
		});
	});
});

describe("sqlFold", () => {
	it("nests one REPLACE per fold, ASCII only", () => {
		const sql = sqlFold("x");
		expect(sql.match(/REPLACE\(/g)).toHaveLength(SQL_FOLDS.length);
		expect(sql).toMatch(/^[\x20-\x7e]+$/);
		const [from, to] = SQL_FOLDS[0];
		expect(sql.startsWith(`${"REPLACE(".repeat(SQL_FOLDS.length)}x,char(${from}),char(${to}))`)).toBe(true);
		expect(sql.endsWith(",char(1648),'')")).toBe(true); // the superscript alef is the last fold
	});

	it("folds like normalize for every letter, digit and zero-width character it covers", () => {
		for (const [from, to] of SQL_FOLDS) {
			expect(normalize(String.fromCodePoint(from)), from.toString(16)).toBe(to === null ? "" : String.fromCodePoint(to));
		}
	});
});
