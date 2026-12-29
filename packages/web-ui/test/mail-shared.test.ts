// Mail's page is static files, so it gets the shared search code as generated copies: the TypeScript with its types
// stripped. `npx vitest run -u` in packages/web-ui rewrites them.
import { readFileSync } from "node:fs";
import { stripTypeScriptTypes } from "node:module";
import { describe, expect, it } from "vitest";

const FILES = {
	"dates.js": "../../items/src/dates.ts",
	"fold.js": "../../items/src/fold.ts",
	"query.js": "../../items/src/query.ts",
	"search-filters.js": "../src/search-filters.ts",
};

/** Package and file imports as the sibling files of the copies. */
const local = (code: string) =>
	code
		.replaceAll('from "@coco/calendar"', 'from "../calendar.js"')
		.replaceAll('from "@coco/items"', 'from "./query.js"')
		.replace(/from "\.\/(dates|fold|query)"/g, 'from "./$1.js"');

describe("the shared search code in Mail's page", () => {
	for (const [name, source] of Object.entries(FILES))
		it(`${name} is what ${source} says`, async () => {
			const code = local(stripTypeScriptTypes(readFileSync(new URL(source, import.meta.url), "utf8")));
			const header = `// Generated from ${source.replace(/^(\.\.\/)+/, "packages/").replace("packages/src", "packages/web-ui/src")} (packages/web-ui/test/mail-shared.test.ts). Don't edit.\n`;
			await expect(header + code).toMatchFileSnapshot(`../../../workers/mail/public/shared/${name}`);
		});
});

describe("the calendar code in coco.js", () => {
	it("calendar-script.ts is what packages/calendar says", async () => {
		const code = stripTypeScriptTypes(readFileSync(new URL("../../calendar/src/dates.ts", import.meta.url), "utf8"), { mode: "transform" })
			.replace(/^export /gm, "")
			.replace(/^\s*\/\/.*\n/gm, "");
		const file = `// Generated from packages/calendar/src/dates.ts (packages/web-ui/test/mail-shared.test.ts). Don't edit.\nexport const CALENDAR_JS = ${JSON.stringify(code)};\n`;
		await expect(file).toMatchFileSnapshot("../src/calendar-script.ts");
	});
});
