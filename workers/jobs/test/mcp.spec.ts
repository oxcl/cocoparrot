import { env, SELF } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ROUTES } from "../src/api";
import { RIGHTS } from "../src/caller";
import { KINDS } from "../src/work/claims";
import { BASE, agent, call, job, ok, posting, signIn, unique } from "./helpers";

const MCP = `${BASE}/mcp`;
const NOW = "2026-07-28";

const raw = (key: string | null, body: unknown, headers: Record<string, string> = {}) =>
	SELF.fetch(MCP, { method: "POST", headers: { "content-type": "application/json", accept: "application/json, text/event-stream", ...(key && { authorization: `Bearer ${key}` }), ...headers }, body: typeof body === "string" ? body : JSON.stringify(body) });
/** As assistants with the handshake ask. */
async function rpc(key: string, method: string, params: object = {}): Promise<any> {
	const res = await raw(key, { jsonrpc: "2.0", id: 7, method, params });
	expect(res.status).toBe(200);
	const answer = await res.json<any>();
	expect(answer.id).toBe(7);
	return answer.error ? answer : answer.result;
}
const toolsOf = async (key: string): Promise<any[]> => (await rpc(key, "tools/list")).tools;
/** Calls a tool; the text it answers. */
async function use(key: string, name: string, args: object = {}): Promise<{ text: string; isError: boolean }> {
	const r = await rpc(key, "tools/call", { name, arguments: args });
	return { text: r.content[0].text, isError: r.isError };
}

describe("the MCP server", () => {
	it("says of every field of a result what it is", async () => {
		const { properties } = (await toolsOf((await agent(["work"])).key)).find((x) => x.name === "complete_work").inputSchema;
		for (const [kind, { example }] of Object.entries(KINDS)) {
			for (const [name, value] of Object.entries(example)) {
				const is = Array.isArray(value) ? "array" : Number.isInteger(value) ? "integer" : typeof value;
				expect(properties[name].type, `${kind}.${name}`).toBe(is);
				if (Array.isArray(value)) expect(properties[name].items.type, `${kind}.${name}`).toBe(typeof value[0]);
			}
		}
	});

	it("greets both kinds of assistants", async () => {
		const { key, name } = await agent(["search"]);
		const hello = await rpc(key, "initialize", { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "t", version: "1" } });
		expect(hello).toMatchObject({ protocolVersion: "2025-06-18", capabilities: { tools: {} }, serverInfo: { name: "coco-jobs" } });
		expect(hello.instructions).toContain(name);
		expect(hello.instructions.slice(0, 512)).toContain("call read_guide first");
		expect((await rpc(key, "initialize", { protocolVersion: "1999-01-01" })).protocolVersion).toBe("2025-11-25");
		expect((await raw(key, { jsonrpc: "2.0", method: "notifications/initialized" })).status).toBe(202);

		const params = { _meta: { "io.modelcontextprotocol/protocolVersion": NOW } };
		const discover = await raw(key, { jsonrpc: "2.0", id: "a", method: "server/discover", params }, { "MCP-Protocol-Version": NOW, "Mcp-Method": "server/discover" });
		expect((await discover.json<any>()).result).toMatchObject({ resultType: "complete", supportedVersions: expect.arrayContaining([NOW, "2025-11-25"]), cacheScope: "private" });
	});

	it("holds what 2026-07-28 says about headers, versions and methods", async () => {
		const { key } = await agent(["search"]);
		const ask = async (method: string, extra: object, headers: Record<string, string>, version = NOW) => {
			const res = await raw(key, { jsonrpc: "2.0", id: 1, method, params: { _meta: { "io.modelcontextprotocol/protocolVersion": version }, ...extra } }, headers);
			const body = await res.json<any>();
			return [res.status, body.error?.code ?? 0, body.error?.data];
		};
		const right = { "MCP-Protocol-Version": NOW, "Mcp-Method": "tools/call", "Mcp-Name": "read_guide" };
		expect(await ask("tools/call", { name: "read_guide" }, right)).toEqual([200, 0, undefined]);
		expect(await ask("tools/call", { name: "read_guide" }, { ...right, "Mcp-Name": `=?base64?${btoa("read_guide")}?=` })).toEqual([200, 0, undefined]);
		for (const wrong of ["other", "", "=?base64?%%?="]) expect((await ask("tools/call", { name: "read_guide" }, { ...right, "Mcp-Name": wrong }))[1]).toBe(-32020);
		expect((await ask("tools/list", {}, right)).slice(0, 2)).toEqual([400, -32020]);
		expect((await ask("tools/list", {}, { "Mcp-Method": "tools/list" })).slice(0, 2)).toEqual([400, -32020]);
		expect(await ask("tools/list", {}, { "MCP-Protocol-Version": "2099-01-01", "Mcp-Method": "tools/list" }, "2099-01-01")).toEqual([400, -32022, { supported: expect.arrayContaining([NOW]), requested: "2099-01-01" }]);
		expect((await ask("prompts/list", {}, { "MCP-Protocol-Version": NOW, "Mcp-Method": "prompts/list" })).slice(0, 2)).toEqual([404, -32601]);
		expect((await rpc(key, "prompts/list")).error.code).toBe(-32601);
	});

	it("refuses what isn't a request", async () => {
		const { key } = await agent(["search"]);
		for (const [body, code] of [["{", -32700], ["[]", -32600], [{ id: 1, method: "ping" }, -32600]] as const) {
			const res = await raw(key, body);
			expect([res.status, (await res.json<any>()).error.code]).toEqual([400, code]);
		}
		for (const method of ["GET", "DELETE"]) {
			const res = await SELF.fetch(MCP, { method, headers: { authorization: `Bearer ${key}` } });
			expect([res.status, res.headers.get("allow")]).toEqual([405, "POST"]);
		}
		expect((await raw(key, `"${"x".repeat(2 * 1024 * 1024)}"`)).status).toBe(413);
	});

	it("is only for agents, by the key in the header, and says where to sign in", async () => {
		const list = { jsonrpc: "2.0", id: 1, method: "tools/list" };
		const { id, key } = await agent();
		const where = `Bearer resource_metadata="${BASE}/.well-known/oauth-protected-resource/mcp"`;
		for (const res of [await raw(null, list), await raw("ck_nothing", list), await raw(null, list, { cookie: `coco_at=${signIn()}` }), await raw(null, list, { cookie: `coco_at=${key}` }), await SELF.fetch(MCP)])
			expect([res.status, res.headers.get("www-authenticate")]).toEqual([401, where]);
		expect((await raw(signIn(), list)).status).toBe(403);
		expect((await raw(key, list)).status).toBe(200);
		await ok(signIn(), "DELETE", `/agents/${id}`);
		expect((await raw(key, list)).ok).toBe(false);
	});

	it("has a tool for each endpoint of the key, and no other", async () => {
		const names = ROUTES.flatMap((r) => (r.access === "owner" ? [] : [r.tool]));
		expect(new Set(names).size).toBe(names.length);
		for (const name of names) expect(name).toMatch(/^[a-z_]{3,40}$/);
		for (const right of RIGHTS) {
			const { key } = await agent([right]);
			const guide = await ok<string>(key, "GET", "/guide");
			const expected = ROUTES.flatMap((r) => (r.access !== "owner" && guide.includes(`- \`${r.method} ${r.path}\``) ? [r.tool] : []));
			const tools = await toolsOf(key);
			expect(tools.map((t) => t.name)).toEqual(expected);
			for (const t of tools) {
				expect(t.description, t.name).not.toMatch(/`(GET|POST|PUT|DELETE) |\?\w+=/);
				expect(t.annotations.readOnlyHint, t.name).toBe(/^(read|list)_/.test(t.name));
			}
		}
		const { key } = await agent(["search"]);
		expect((await rpc(key, "tools/call", { name: "next_work" })).error.code).toBe(-32602);
		expect((await rpc(key, "tools/call", { name: "toString" })).error.code).toBe(-32602);
	});

	it("gives the guide in the words of its tools", async () => {
		const { key } = await agent();
		const { text } = await use(key, "read_guide");
		expect(text).toContain("`open_run`");
		expect(text).toContain("`next_work`");
		expect(text).not.toMatch(/\b(GET|POST|PUT|DELETE) \/|\/api|Bearer|User-Agent|1010|## Endpoints|\?runId/);
		expect(text).not.toMatch(/\b(undefined|false|null)\n/);
		expect(await ok<string>(key, "GET", "/guide")).toContain("`POST /work/next`");
	});

	it("does a whole run, with the checks of the API", async () => {
		const { key } = await agent();
		const { run } = JSON.parse((await use(key, "open_run", { key: unique(), purpose: "Look for jobs" })).text);
		const wanted = posting();
		expect(await use(key, "save_job", { ...wanted, runId: crypto.randomUUID() })).toMatchObject({ isError: true, text: expect.stringContaining("Error 4") });
		const saved = JSON.parse((await use(key, "save_job", { ...wanted, runId: run.id })).text);
		expect(saved.job.title).toBe(wanted.title);
		const found = JSON.parse((await use(key, "list_jobs", { q: wanted.company })).text);
		expect(found.jobs.map((j: any) => j.id)).toEqual([saved.job.id]);

		const next = await use(key, "next_work");
		const { work, how, then } = JSON.parse(next.text);
		expect(then).toContain("`complete_work`");
		expect(JSON.stringify(how)).toContain("`list_jobs`");
		expect(JSON.stringify([how, then])).not.toMatch(/\b(GET|POST|PUT|DELETE) \//);
		const mine = work.find((w: any) => w.job.id === saved.job.id);
		const done = await use(key, "complete_work", { id: mine.id, claim: mine.claim, runId: run.id, verdict: "apply", line: "Made up", priority: 3, reasons: ["Made up"], details: { salary: "unknown", language: "English", visa: "unknown" } });
		expect(done.isError, done.text).toBe(false);

		const note = JSON.parse((await use(key, "add_note", { id: saved.job.id, text: "Made up", runId: run.id })).text);
		expect((await use(key, "delete_note", { id: note.id, runId: run.id })).isError).toBe(false);
		const closed = await use(key, "close_run", { id: run.id, looked: 1, found: 1, skipped: [], problems: "" });
		expect(JSON.parse(closed.text).run.closedAt).toBeTruthy();
	});

	it("says what is wrong with a call", async () => {
		const { key } = await agent();
		const j = await job();
		expect(await use(key, "read_job", {})).toEqual({ isError: true, text: "Error 400: id is missing" });
		expect((await use(key, "read_job", { id: j.id, more: 1 })).text).toContain("takes no more");
		expect((await use(key, "read_job", { id: "../agents" })).text).toMatch(/^Error 4/);
		expect((await use(key, "release_work", { id: crypto.randomUUID(), claim: crypto.randomUUID() })).text).toMatch(/^Error 404/);
	});

	it("tells an agent that works all it needs, without the guide", async () => {
		const { key } = await agent(["work"]);
		expect((await rpc(key, "initialize", {})).instructions).toMatch(/call next_work: .* until it says that nothing is left/);
		const complete = (await toolsOf(key)).find((t) => t.name === "complete_work").inputSchema;
		expect(complete.properties).toMatchObject({ id: { type: "string" }, claim: { type: "string" }, priority: { type: "integer" }, reasons: { type: "array" }, contacts: { type: "array" }, letter: { type: "object" } });
		expect(complete.properties).not.toHaveProperty("runId");
	});
});

// ---------- Signing in ----------

const BACK = "https://assistant.example/callback";
const VERIFIER = "made-up-verifier-made-up-verifier-made-up-verifier";
const s256 = async (text: string) => btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text))))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const FORM = { origin: BASE, "content-type": "application/x-www-form-urlencoded" };
const form = (path: string, fields: Record<string, string>, cookie = "") => SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { ...FORM, cookie }, body: new URLSearchParams(fields).toString(), redirect: "manual" });
const page = (path: string, cookie = "") => SELF.fetch(`${BASE}${path}`, { headers: { cookie }, redirect: "manual" });
const sessionIn = (res: Response) => res.headers.getSetCookie().find((c) => c.startsWith("coco_at="))!.split(";")[0];
const login = async () => sessionIn(await form("/login", { username: "owner", password: "password" }));

const register = (body: object) => SELF.fetch(`${BASE}/oauth/register`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
const newClient = async (uris = [BACK], name = "Assistant") => (await (await register({ client_name: name, redirect_uris: uris })).json<any>()).client_id as string;
const authorize = async (over: Record<string, string> = {}) =>
	`/oauth/authorize?${new URLSearchParams({ response_type: "code", client_id: over.client_id ?? (await newClient()), redirect_uri: BACK, code_challenge: await s256(VERIFIER), code_challenge_method: "S256", state: "s t&1", resource: MCP, ...over })}`;
const backOf = (res: Response) => new URL(res.headers.get("refresh")!.replace("0; url=", ""));
const token = (fields: Record<string, string>) => SELF.fetch(`${BASE}/oauth/token`, { method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" }, body: new URLSearchParams({ grant_type: "authorization_code", redirect_uri: BACK, code_verifier: VERIFIER, ...fields }).toString() });

describe("signing in to the MCP server", () => {
	afterEach(() => vi.unstubAllGlobals());

	it("says where everything is, and nothing for what isn't there", async () => {
		for (const path of ["/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource"]) expect(await (await page(path)).json()).toMatchObject({ resource: MCP, authorization_servers: [BASE] });
		expect(await (await page("/.well-known/oauth-authorization-server")).json()).toMatchObject({ issuer: BASE, authorization_endpoint: `${BASE}/oauth/authorize`, token_endpoint: `${BASE}/oauth/token`, code_challenge_methods_supported: ["S256"] });
		expect((await page("/.well-known/openid-configuration")).status).toBe(404);
	});

	it("goes from registering to a key that works, once", async () => {
		const client_id = await newClient();
		const cookie = await login();
		const path = await authorize({ client_id });
		const shown = await (await page(path, cookie)).text();
		for (const said of ["“Assistant”", "assistant.example"]) expect(shown).toContain(said);
		expect(shown).not.toMatch(/name="rights"[^>]*checked/);

		const name = `Assistant ${unique()}`;
		const res = await form(path, { name, rights: "search" }, cookie);
		expect(res.status, await res.clone().text()).toBe(200);
		const back = backOf(res);
		expect(back.origin + back.pathname).toBe(BACK);
		expect([back.searchParams.get("state"), back.searchParams.get("iss")]).toEqual(["s t&1", BASE]);
		const code = back.searchParams.get("code")!;

		const row = await env.DB.prepare("SELECT * FROM jobs_oauth_codes ORDER BY expires_at DESC LIMIT 1").first();
		expect(JSON.stringify(row)).not.toContain(code);
		const got = await token({ code, client_id });
		expect([got.status, got.headers.get("cache-control")]).toEqual([200, "no-store"]);
		const { access_token, token_type } = await got.json<any>();
		expect(token_type).toBe("Bearer");
		expect(JSON.stringify(row)).not.toContain(access_token);
		expect((await rpc(access_token, "initialize", {})).instructions).toContain(name);
		expect((await toolsOf(access_token)).map((t) => t.name)).toContain("save_job");

		const again = await token({ code, client_id });
		expect([again.status, (await again.json<any>()).error]).toEqual([400, "invalid_grant"]);
	});

	it("gives nothing for a code of somebody else, a wrong verifier or one that is too old, and burns it", async () => {
		const client_id = await newClient();
		const cookie = await login();
		const code = async () => backOf(await form(await authorize({ client_id }), { name: `A ${unique()}`, rights: "search" }, cookie)).searchParams.get("code")!;
		for (const wrong of <Record<string, string>[]>[{ client_id: await newClient([BACK], "Other") }, { code_verifier: `${VERIFIER}x` }, { redirect_uri: "https://assistant.example/other" }]) {
			const c = await code();
			expect((await (await token({ code: c, client_id, ...wrong })).json<any>()).error).toBe("invalid_grant");
			expect((await token({ code: c, client_id })).status).toBe(400);
		}
		const old = await code();
		await env.DB.prepare("UPDATE jobs_oauth_codes SET expires_at = 1").run();
		expect((await token({ code: old, client_id })).status).toBe(400);
		expect((await (await token({ code: "x", client_id, grant_type: "refresh_token" })).json<any>()).error).toBe("unsupported_grant_type");
	});

	it("connects an agent there is again, and locks its old key out", async () => {
		const a = await agent(["search"]);
		const client_id = await newClient();
		const cookie = await login();
		const res = await form((await authorize({ client_id })).replace("authorize?", "authorize/again?"), { agent: a.id }, cookie);
		const { access_token } = await (await token({ code: backOf(res).searchParams.get("code")!, client_id })).json<any>();
		expect((await rpc(access_token, "initialize", {})).instructions).toContain(a.name);
		expect((await call(a.key, "GET", "/guide")).status).toBe(401);
		expect((await ok(signIn(), "GET", "/activity?filter=all")).activity.some((x: any) => x.action === "agent.key" && x.summary.includes(a.name))).toBe(true);
	});

	it("asks for the owner first, and comes back to the question after signing in", async () => {
		const path = await authorize();
		const to = (await page(path)).headers.get("location")!;
		expect(to).toBe(`/login?next=${encodeURIComponent(path)}`);
		expect((await form(to, { username: "owner", password: "password" })).headers.get("location")).toBe(path);
		for (const elsewhere of ["https://evil.example/", "//evil.example", "/oauth/authorize.evil", "/logout"]) expect((await form(`/login?next=${encodeURIComponent(elsewhere)}`, { username: "owner", password: "password" })).headers.get("location")).toBe("/");
		expect((await form(path, { name: "X", rights: "search" })).status).toBe(401);
		const member = sessionIn(await form("/login", { username: "alice", password: "password" }));
		expect((await form(path, { name: "X", rights: "search" }, member)).status).toBe(403);
		const foreign = await SELF.fetch(`${BASE}${path}`, { method: "POST", headers: { ...FORM, origin: "https://evil.example", cookie: await login() }, body: "name=X&rights=search" });
		expect(foreign.status).toBe(403);
	});

	it("never sends the browser to an address that wasn't named before", async () => {
		const cookie = await login();
		const res = await page(await authorize({ redirect_uri: "https://evil.example/" }), cookie);
		expect(res.status).toBe(400);
		expect(res.headers.get("refresh")).toBeNull();
		for (const uri of ["http://evil.example/", "javascript:alert(1)", "data:text/html,x", "https://a.example/#x", "https://u:p@a.example/"]) expect((await register({ redirect_uris: [uri] })).status, uri).toBe(400);
		expect((await page(await authorize({ client_id: "nobody" }), cookie)).status).toBe(400);
		// A program on this computer listens on another port each time.
		const local = await newClient(["http://localhost:1234/callback"]);
		expect((await page(await authorize({ client_id: local, redirect_uri: "http://localhost:9999/callback" }), cookie)).status).toBe(200);
		expect((await page(await authorize({ client_id: local, redirect_uri: "http://localhost:9999/other" }), cookie)).status).toBe(400);
	});

	it("tells the assistant what it asked wrongly", async () => {
		const cookie = await login();
		for (const [over, error] of [[{ code_challenge_method: "plain" }, "invalid_request"], [{ response_type: "token" }, "unsupported_response_type"], [{ resource: "https://other.example/mcp" }, "invalid_target"]] as const)
			expect(backOf(await page(await authorize(over), cookie)).searchParams.get("error")).toBe(error);
	});

	it("reads who a client is at its own address, only for the owner", async () => {
		const id = "https://assistant.example/client.json";
		let document: object = { client_id: id, client_name: "Known <b>", redirect_uris: [BACK] };
		const fetched = vi.fn(async () => Response.json(document));
		vi.stubGlobal("fetch", fetched);
		await page(await authorize({ client_id: id }));
		expect(fetched).not.toHaveBeenCalled();
		const cookie = await login();
		const shown = await page(await authorize({ client_id: id }), cookie);
		expect(shown.status).toBe(200);
		expect(await shown.text()).toContain("“Known &lt;b&gt;”");
		document = { client_id: "https://other.example/", redirect_uris: [BACK] };
		expect((await page(await authorize({ client_id: id }), cookie)).status).toBe(502);
	});

	it("says how to connect", async () => {
		const { address, ways } = await ok(signIn(), "GET", "/connect");
		expect(address).toBe(MCP);
		expect(ways.map((w: any) => w.title)).toEqual(["ChatGPT", "Claude", "Claude Code", "Another assistant"]);
		expect(await (await page("/control/connect", await login())).text()).toContain(MCP);
		const made = await ok(signIn(), "POST", "/agents", { name: unique(), rights: ["search"] });
		expect(made.mcp).toContain(`Authorization: Bearer ${made.key}`);
	});
});
