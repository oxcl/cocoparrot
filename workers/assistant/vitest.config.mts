import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { defineConfig } from "vitest/config";

/** An app with tools. It keeps what it was asked; user 2 doesn't have it. */
const fakeBirthday = {
	name: "coco-birthday-api",
	modules: true,
	compatibilityDate: "2026-12-01",
	script: `import { WorkerEntrypoint } from "cloudflare:workers";
		let seen = [];
		const tool = (name, annotations) => ({ name, description: name, inputSchema: { type: "object" }, annotations });
		export class McpService extends WorkerEntrypoint {
			async fetch() { const all = seen; seen = []; return Response.json(all); }
			async answer(userId, { id, method, params }) {
				seen.push({ userId, method, name: params.name, arguments: params.arguments });
				if (userId === 2) return { jsonrpc: "2.0", id, error: { code: -32000, message: "This user doesn't have Coco Birthday" } };
				const result = method === "initialize" ? { instructions: "Keeps birthdays." }
					: method === "tools/call" ? { content: [{ type: "text", text: "Sara, in 3 days" }] }
					: params.cursor ? { tools: [tool("add.person", { readOnlyHint: false, destructiveHint: false }), tool("update_person", { destructiveHint: true }), tool("unsure")] }
					: { tools: [tool("list_people", { readOnlyHint: true })], nextCursor: "2" };
				return { jsonrpc: "2.0", id, result };
			}
		}
		export default { fetch: () => new Response("no") };`,
};

/** An app that may also change and delete. */
const fakeCalendar = {
	name: "coco-calendar-api",
	modules: true,
	compatibilityDate: "2026-12-01",
	script: `import { WorkerEntrypoint } from "cloudflare:workers";
		export class McpService extends WorkerEntrypoint {
			async answer(userId, { id, method, params }) {
				if (userId === 2) return { jsonrpc: "2.0", id, error: { code: -32000, message: "This user doesn't have Coco Calendar" } };
				const result = method === "initialize" ? { instructions: "Reminds the user." }
					: method === "tools/call" ? { content: [{ type: "text", text: params.name + " " + JSON.stringify(params.arguments) }] }
					: { tools: [{ name: "delete_event", description: "", inputSchema: { type: "object" }, annotations: { readOnlyHint: false, destructiveHint: true } }] };
				return { jsonrpc: "2.0", id, result };
			}
		}
		export default { fetch: () => new Response("no") };`,
};

/** Workers AI: answers what the test prepared, and keeps what it was asked. A decision that says nothing about a question is sure that the sentence is for Coco and needs thinking. */
const fakeModels = {
	name: "models",
	modules: true,
	compatibilityDate: "2026-12-01",
	script: `import { WorkerEntrypoint } from "cloudflare:workers";
		let heard = [], decided = [], asked = [], written = new Map();
		const usual = { to_coco: 1, cut_off: 0, what: ["other", 1], app: ["none", 1], tap: ["none", 1] };
		export class Models extends WorkerEntrypoint {
			async fetch(request) {
				if (request.method === "POST") ({ heard = [], decided = [] } = await request.json());
				const all = asked; asked = [];
				return Response.json(all);
			}
			async run(model, input) {
				// The same recording comes several times, and counts once.
				const recording = input.audio && input.audio + input.language;
				if (written.has(recording)) return written.get(recording);
				asked.push({ model, input });
				if (model.includes("whisper")) {
					const next = heard.shift();
					if (next === undefined) throw new Error("no capacity");
					written.set(recording, typeof next === "string" ? { text: next } : next);
					return written.get(recording);
				}
				const next = decided.shift() ?? {};
				if (next === "down") throw new Error("no capacity");
				return { answers: Object.fromEntries(Object.entries(input.questions).map(([id, q]) => {
					const a = next[id] ?? usual[id];
					return [id, q.type === "noul" ? { noul: a } : { choice: a[0], confidence: a[1], probabilities: {} }];
				})) };
			}
		}
		export default { fetch: () => new Response("no") };`,
};

// Tests run inside workerd with the real wrangler.jsonc bindings; AUTH is the fake Coco Auth of @coco/auth-sdk, AI the models above, and
// OpenAI is faked in test/openai.ts.
export default defineConfig({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./wrangler.jsonc" },
			remoteBindings: false,
			miniflare: {
				// The real one goes out of the way.
				ai: { binding: "UNUSED" },
				serviceBindings: { AI: { name: "models", entrypoint: "Models" } },
				workers: [fakeBirthday, fakeCalendar, fakeModels, fakeAuthWorker({
					sessionApp: "assistant",
					apps: ["mail", "assistant"],
					users: [
						{ id: 1, username: "owner", kind: "owner" },
						{ id: 2, username: "alice", kind: "member", apps: ["assistant"] },
						{ id: 5, username: "mallory", kind: "member", apps: [] },
					],
				})],
			},
		}),
	],
});
