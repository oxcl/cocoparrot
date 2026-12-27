import assert from "node:assert/strict";
import { test } from "node:test";
import { back } from "../public/back.js";

const state = "com.cocoparrot.birthday.abcdefghijklmnop";

test("an answer goes to the app that asked", () => {
	assert.equal(back(`?code=a%2Bb&scope=x&state=${state}`), `com.cocoparrot.birthday://cloudflare?code=a%2Bb&state=${state}`);
	assert.equal(back(`?error=access_denied&state=${state}`), `com.cocoparrot.birthday://cloudflare?state=${state}&error=access_denied`);
});

test("nowhere else", () => {
	for (const s of ["javascript.abcdefghijklmnop", "com.other.app.abcdefghijklmnop", "com.cocoparrot.birthday", "com.cocoparrot.birthday.x://evil", `https://evil.example/${state}`])
		assert.equal(back(`?code=c&state=${encodeURIComponent(s)}`), null);
	assert.equal(back("?code=c"), null);
	assert.equal(back(`?state=${state}`), null);
});
