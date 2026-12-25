// The executable contract shared with the phone (android/core/items runs the same files): every case must pass.
import { describe, expect, it } from "vitest";
import normalizeCases from "../fixtures/normalize.json";
import queryCases from "../fixtures/query.json";
import { normalize, parse } from "../src";

describe("fixtures/normalize.json", () => {
	it.each(normalizeCases.cases.map((c) => [c.input, c.output]))("normalize(%j) = %j", (input, output) => {
		expect(normalize(input)).toBe(output);
	});
});

describe("fixtures/query.json", () => {
	it.each(queryCases.cases.map((c) => [c.input, c]))("parse(%j)", (_input, c) => {
		const extraKeys = "extraKeys" in c ? (c.extraKeys as string[]) : [];
		expect(parse(c.input, extraKeys)).toEqual(c.output);
	});
});
