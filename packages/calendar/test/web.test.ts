// web/calendar.js is src/dates.ts for browsers: the same code with the types taken out, checked in so that pages can
// serve it as it is. `npm run web -w @coco/calendar` writes it again.
import { readFileSync } from "node:fs";
import { stripTypeScriptTypes } from "node:module";
import { describe, expect, it } from "vitest";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

describe("the browser's copy", () => {
	it("is the source without its types", () => {
		expect(read("../web/calendar.js")).toBe(stripTypeScriptTypes(read("../src/dates.ts")));
	});
});
