// The schema after every migration: the old logins are gone, people and devices belong to Coco Auth users.
import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";

const columns = async (table: string) => (await env.DB.prepare(`SELECT name FROM pragma_table_info('${table}')`).all<{ name: string }>()).results.map((r) => r.name);

describe("schema", () => {
	it("has no tables from the old logins", async () => {
		const { results } = await env.DB.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").all<{ name: string }>();
		const tables = results.map((r) => r.name);
		for (const old of ["users", "members", "api_keys", "agent_seen", "login_attempts"]) expect(tables).not.toContain(old);
		expect(tables).toEqual(expect.arrayContaining(["accounts", "messages", "people", "person_seen", "devices"]));
	});

	it("people and devices are keyed by the Coco Auth user", async () => {
		expect(await columns("people")).toEqual(["id", "auth_user_id", "kind", "scopes", "accounts", "perspective", "created_at"]);
		expect(await columns("devices")).toEqual(["session_id", "auth_user_id", "transport", "token", "preview", "created_at", "last_seen"]);
	});
});
