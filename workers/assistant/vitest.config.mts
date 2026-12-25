import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
import { fakeAiWorker } from "@coco/ai-sdk/testing/vitest";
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

// Tests run inside workerd with the real wrangler.jsonc bindings; AUTH is the fake Coco Auth of @coco/auth-sdk, AI the fake Coco AI of @coco/ai-sdk, and
// OpenAI is faked in test/openai.ts.
export default defineConfig({
	plugins: [
		cloudflareTest({
			wrangler: { configPath: "./wrangler.jsonc" },
			miniflare: {
				workers: [fakeBirthday, fakeCalendar, fakeAiWorker(), fakeAuthWorker({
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
