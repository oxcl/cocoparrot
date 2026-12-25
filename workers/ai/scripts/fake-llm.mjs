#!/usr/bin/env node
// A fake LLM for local development: speaks chat completions. It "translates" into made-up sentences of the target
// language, keeping markers, numbers and punctuation, and answers tool-calling turns (agentic search) from a script
// (POST /script, packages/ai-sdk/src/testing/scripted-model.js). Costs nothing and needs no key.
// docs/ai/API.md, "Local development".
//   node scripts/fake-llm.mjs [--port 8799] [--delay 1500] [--broken]
// --delay   milliseconds before every answer (to see the "Translating…" pill and the search's steps)
// --broken  drops the markers of every other text, as a careless model would
import { createServer } from "node:http";
import { parseArgs } from "node:util";
import { nextTurn, script } from "../../../packages/ai-sdk/src/testing/scripted-model.js";

const { values } = parseArgs({ options: { port: { type: "string", default: "8799" }, delay: { type: "string", default: "0" }, broken: { type: "boolean", default: false } } });

const WORDS = {
	en: "the letter about our new house and a small garden near the river with good news for you from all friends today",
	fa: "نامه درباره خانه جدید ما و باغ کوچک نزدیک رودخانه با خبر خوب برای شما از همه دوستان امروز",
	hy: "նամակը մեր նոր տան և փոքրիկ այգու մասին գետի մոտ լավ լուրով ձեզ համար բոլոր ընկերներից այսօր",
	ru: "письмо о нашем новом доме и маленьком саде у реки с хорошей новостью для вас от всех друзей сегодня",
};
const SCRIPTS = [
	["hy", /\p{Script=Armenian}/gu],
	["fa", /\p{Script=Arabic}/gu],
	["ru", /\p{Script=Cyrillic}/gu],
	["en", /\p{Script=Latin}/gu],
];

const languageOf = (text) => SCRIPTS.map(([code, re]) => [code, text.match(re)?.length ?? 0]).sort((a, b) => b[1] - a[1])[0][0];

function pseudo(text, target) {
	const words = (WORDS[target] ?? WORDS.en).split(" ");
	let n = [...text].reduce((h, c) => (h * 31 + c.codePointAt(0)) >>> 0, 7);
	let first = true;
	return text.replace(/<\/?\d+\/?>|[\p{L}\p{M}\u200c'’]+/gu, (m) => {
		if (m[0] === "<") return m;
		const word = words[n++ % words.length];
		const out = first ? word[0].toUpperCase() + word.slice(1) : word;
		first = false;
		return out;
	});
}

const server = createServer(async (req, res) => {
	let body = "";
	for await (const chunk of req) body += chunk;
	const reply = (status, value) => res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));
	const pause = () => new Promise((done) => setTimeout(done, Number(values.delay)));
	let request;
	try {
		request = JSON.parse(body);
	} catch {
		return reply(400, { error: { message: "Not JSON" } });
	}
	if (req.url === "/script") {
		script.push(...request);
		return reply(200, { queued: script.length });
	}
	if (request.tools) {
		await pause();
		const turn = await nextTurn(request.messages);
		if (turn.error) return reply(turn.status, { error: { message: turn.error } });
		console.log(`turn: ${turn.toolCalls.map((c) => `${c.name} ${c.arguments}`).join(", ") || "text"}`);
		const tool_calls = turn.toolCalls.map((c, i) => ({ id: `call_${Date.now()}_${i}`, type: "function", function: c }));
		return reply(200, { choices: [{ message: { role: "assistant", content: turn.text, ...(tool_calls.length ? { tool_calls } : {}) } }] });
	}
	let target;
	let texts;
	try {
		const user = request.messages[1].content;
		target = /^Target language: .*?\(([a-z]{2,3})/.exec(user)[1];
		texts = JSON.parse(user.slice(user.indexOf("\nTexts:\n") + 8));
	} catch {
		return reply(400, { error: { message: "Not a translation request" } });
	}
	const answer = texts.map(({ i, text }) => {
		const from = languageOf(text.replace(/<\/?\d+\/?>/g, ""));
		const out = from === target ? text : pseudo(text, target);
		return { i, from, text: values.broken && i % 2 === 0 ? out.replace(/<\/?\d+\/?>/g, "") : out };
	});
	console.log(`call: ${texts.length} texts, ${texts.reduce((n, t) => n + t.text.length, 0)} characters, to ${target}`);
	await pause();
	reply(200, { choices: [{ message: { role: "assistant", content: JSON.stringify(answer) } }] });
});
server.listen(Number(values.port), "127.0.0.1", () => console.log(`fake LLM on http://127.0.0.1:${values.port}/v1/chat/completions`));
