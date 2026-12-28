// The schema after every migration: no credentials of messenger's own, devices are phone installations.
import { env } from "cloudflare:test";
import { describe, expect, it } from "vitest";

const columns = async (table: string) => (await env.DB.prepare(`SELECT name FROM pragma_table_info('${table}')`).all<{ name: string }>()).results.map((r) => r.name);

describe("schema", () => {
	it("keeps no passwords, keys or device tokens", async () => {
		const { results } = await env.DB.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").all<{ name: string }>();
		expect(results.map((r) => r.name)).not.toContain("messenger_api_keys");
		expect(await columns("messenger_users")).toEqual(["id", "username", "kind", "feed_since", "created_at", "auth_user_id"]);
		expect(await columns("messenger_devices")).toEqual(["id", "user_id", "name", "installation_id", "session_id", "push_token", "created_at", "last_seen_at", "push_transport"]);
	});

	it("messages keep their folded search text, with no backfill marker", async () => {
		const cols = await columns("messenger_messages");
		expect(cols).toContain("search");
		expect(cols).not.toContain("search_v");
		const { results } = await env.DB.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'messenger_messages'").all<{ name: string }>();
		expect(results.map((r) => r.name)).not.toContain("messenger_messages_search_pending");
	});
});
