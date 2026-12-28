// Signing in to the MCP server, for assistants that can't be given a key (ChatGPT, Claude): OAuth 2.1 with PKCE, as the
// MCP specification asks for it. The owner approves on a page of the web app (web/connect.tsx) and says which agent it is;
// what the assistant gets is that agent's key, so there is one kind of credential, kept by Coco Auth and revoked in Control.
import { base64, base64url, fromBase64url, decryptString, encryptString, jsonErrorHandler, noStore, randomToken, sha256, sha256Hex, timingSafeEqual, utf8Decode } from "@coco/worker-kit";
import { Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import { HttpError, now, type AppEnv } from "./lib";

/** Where the metadata of the server is, as its 401 says. */
export const CHALLENGE_PATH = "/.well-known/oauth-protected-resource/mcp";
export const AUTHORIZE_PATH = "/oauth/authorize";
const CODE_MS = 2 * 60_000;

/** The address of the MCP server, below the one of Coco Jobs (`BASE_URL`), which also stands for who gives the keys out. */
export const mcpAddress = (base: string): string => `${base}/mcp`;

// ---------- Who asks ----------

export interface Client {
	id: string;
	/** What it calls itself. Nobody checked that. */
	name: string;
	redirectUris: string[];
}

const LOOPBACK = ["localhost", "127.0.0.1", "[::1]"];

/** An address the browser may be sent back to: https, a program on this computer, or an app that opens its own links. */
function mayReturnTo(uri: unknown): uri is string {
	if (typeof uri !== "string" || uri.length > 500 || !URL.canParse(uri)) return false;
	const { protocol, hostname, hash, username, password } = new URL(uri);
	if (hash || username || password) return false;
	return protocol === "https:" || protocol === "cursor:" || (protocol === "http:" && LOOPBACK.includes(hostname));
}

/** The same address; for a program on this computer whatever its port, which it picks anew each time. */
function sameAddress(registered: string, sent: string): boolean {
	if (registered === sent) return true;
	const [a, b] = [new URL(registered), new URL(sent)];
	if (a.protocol !== "http:" || !LOOPBACK.includes(a.hostname)) return false;
	a.port = b.port = "";
	return a.href === b.href;
}

function readClient(id: string, name: unknown, uris: unknown): Client {
	const redirectUris = Array.isArray(uris) ? uris : [];
	if (!redirectUris.length || redirectUris.length > 10 || !redirectUris.every(mayReturnTo)) throw new HttpError(400, "redirect_uris must be 1 to 10 addresses with https, or of a program on this computer");
	const clean = typeof name === "string" ? name.replace(/[\p{Cc}\p{Cf}\s]+/gu, " ").trim().slice(0, 60) : "";
	return { id, name: clean || "An assistant", redirectUris };
}

/** A client that registers gets its own words back as its id, so nothing is stored and nobody can fill the database. */
const REGISTERED = "dcr.";
const registeredId = ({ name, redirectUris }: Client) => REGISTERED + base64url(JSON.stringify([name, redirectUris]));

const MAX_DOCUMENT = 64 * 1024;

/** The client's own description, at the address that is its id. Only asked for once the owner is signed in. */
async function fetchDocument(id: string): Promise<Record<string, unknown>> {
	const res = await fetch(id, { headers: { Accept: "application/json", "User-Agent": "CocoJobs/1.0" }, redirect: "manual", signal: AbortSignal.timeout(5000) });
	if (res.status !== 200 || !res.body) throw new Error(`answered ${res.status}`);
	const parts: Uint8Array[] = [];
	let size = 0;
	for await (const part of res.body as unknown as AsyncIterable<Uint8Array>) {
		size += part.byteLength;
		if (size > MAX_DOCUMENT) throw new Error("too large");
		parts.push(part);
	}
	const document = JSON.parse(await new Blob(parts as Uint8Array<ArrayBuffer>[]).text());
	if (document?.client_id !== id) throw new Error("describes another client");
	return document;
}

async function clientOf(id: string): Promise<Client> {
	const unknown = () => new HttpError(400, "Coco Jobs doesn't know what sent you here. Remove the connection there and add it again.");
	if (id.length > 8000) throw unknown();
	if (id.startsWith(REGISTERED)) {
		let words: unknown;
		try {
			words = JSON.parse(utf8Decode(fromBase64url(id.slice(REGISTERED.length))));
		} catch {
			throw unknown();
		}
		if (!Array.isArray(words)) throw unknown();
		return readClient(id, words[0], words[1]);
	}
	if (!URL.canParse(id) || new URL(id).protocol !== "https:" || new URL(id).pathname === "/") throw unknown();
	const document = await fetchDocument(id).catch((err) => {
		console.error("client document not read", new URL(id).hostname, String(err));
		throw new HttpError(502, `${new URL(id).hostname} didn't say who it is. Try again in a moment.`);
	});
	return readClient(id, document.client_name, document.redirect_uris);
}

// ---------- What it asks for ----------

export interface Asked {
	client: Client;
	redirectUri: string;
	challenge: string;
	/** The way back, with the answer: `{ code }` or `{ error }`. */
	back(answer: Record<string, string>): string;
	/** Why it can't have what it asks for. */
	refused: string | null;
}

/** Reads the address the assistant sent the browser to. Throws when it can't be sent back: then only the owner is told. */
export async function readAsked(address: string, base: string): Promise<Asked> {
	const url = new URL(address);
	const get = (name: string) => url.searchParams.get(name) ?? "";
	const client = await clientOf(get("client_id"));
	const redirectUri = get("redirect_uri");
	if (!mayReturnTo(redirectUri) || !client.redirectUris.some((r) => sameAddress(r, redirectUri))) throw new HttpError(400, `${client.name} wants to be answered at an address it didn't name before. Don't connect it.`);
	const challenge = get("code_challenge");
	const resource = get("resource");
	const refused =
		get("response_type") !== "code"
			? "unsupported_response_type"
			: get("code_challenge_method") !== "S256" || !/^[\w-]{43}$/.test(challenge)
				? "invalid_request"
				: resource && !isOurs(resource, base)
					? "invalid_target"
					: null;
	const state = url.searchParams.get("state");
	return {
		client,
		redirectUri,
		challenge,
		refused,
		back(answer) {
			const to = new URL(redirectUri);
			for (const [name, value] of Object.entries({ ...answer, ...(state !== null && { state }), iss: base })) to.searchParams.set(name, value);
			return to.href;
		},
	};
}

const isOurs = (resource: string, base: string) => [mcpAddress(base), base].includes(resource.replace(/\/$/, ""));

// ---------- The code ----------

const lock = async (code: string) => base64(await sha256(`key of ${code}`));

/** A code that is worth `key` once, to who began this. */
export async function makeCode(env: AppEnv, { client, redirectUri, challenge }: Asked, key: string): Promise<string> {
	const code = randomToken(32);
	await env.DB.prepare("INSERT INTO jobs_oauth_codes (hash, client_id, redirect_uri, challenge, key, expires_at) VALUES (?, ?, ?, ?, ?, ?)")
		.bind(await sha256Hex(code), client.id, redirectUri, challenge, await encryptString(await lock(code), key), now() + CODE_MS)
		.run();
	return code;
}

/** Null for a code that is used, too old or somebody else's. It is gone after the first try, whatever came of it. */
async function redeem(env: AppEnv, code: string, sent: { clientId: string; redirectUri: string | null; verifier: string }): Promise<string | null> {
	const row = await env.DB.prepare("DELETE FROM jobs_oauth_codes WHERE hash = ? RETURNING client_id, redirect_uri, challenge, key, expires_at")
		.bind(await sha256Hex(code))
		.first<{ client_id: string; redirect_uri: string; challenge: string; key: string; expires_at: number }>();
	if (!row || row.expires_at < now() || row.client_id !== sent.clientId) return null;
	if (sent.redirectUri !== null && sent.redirectUri !== row.redirect_uri) return null;
	if (!(await timingSafeEqual(base64url(await sha256(sent.verifier)), row.challenge))) return null;
	return decryptString(await lock(code), row.key);
}

export async function forgetOldCodes(env: AppEnv, at: number): Promise<void> {
	await env.DB.prepare("DELETE FROM jobs_oauth_codes WHERE expires_at < ?").bind(at).run();
}

// ---------- Endpoints ----------

export const oauth = new Hono<{ Bindings: AppEnv }>();
oauth.onError(jsonErrorHandler());

const resourceMetadata = (base: string) => ({ resource: mcpAddress(base), authorization_servers: [base], bearer_methods_supported: ["header"], resource_name: "Coco Jobs" });
oauth.get(CHALLENGE_PATH, (c) => c.json(resourceMetadata(c.env.BASE_URL)));
oauth.get("/.well-known/oauth-protected-resource", (c) => c.json(resourceMetadata(c.env.BASE_URL)));

oauth.get("/.well-known/oauth-authorization-server", (c) => {
	const base = c.env.BASE_URL;
	return c.json({
		issuer: base,
		authorization_endpoint: base + AUTHORIZE_PATH,
		token_endpoint: `${base}/oauth/token`,
		registration_endpoint: `${base}/oauth/register`,
		response_types_supported: ["code"],
		grant_types_supported: ["authorization_code"],
		token_endpoint_auth_methods_supported: ["none"],
		code_challenge_methods_supported: ["S256"],
		client_id_metadata_document_supported: true,
		authorization_response_iss_parameter_supported: true,
	});
});
// Assistants look in more places than these. What isn't there has to be a 404, not the sign-in page.
oauth.all("/.well-known/*", (c) => c.json({ error: "not_found" }, 404));

oauth.use("/oauth/token", noStore());
oauth.use("/oauth/register", noStore());
const small = bodyLimit({ maxSize: MAX_DOCUMENT, onError: (c) => c.json({ error: "invalid_request" }, 413) });

oauth.post("/oauth/register", small, async (c) => {
	const body = (await c.req.json().catch(() => null)) as Record<string, unknown> | null;
	let client: Client;
	try {
		client = readClient("", body?.client_name, body?.redirect_uris);
	} catch (err) {
		return c.json({ error: "invalid_redirect_uri", error_description: (err as Error).message }, 400);
	}
	return c.json(
		{ client_id: registeredId(client), client_name: client.name, redirect_uris: client.redirectUris, grant_types: ["authorization_code"], response_types: ["code"], token_endpoint_auth_method: "none" },
		201,
	);
});

oauth.post("/oauth/token", small, async (c) => {
	const form = new URLSearchParams(await c.req.text());
	const refuse = (error: string, description: string) => c.json({ error, error_description: description }, 400);
	if (form.get("grant_type") !== "authorization_code") return refuse("unsupported_grant_type", "Only authorization_code. The token doesn't expire, so there is nothing to refresh");
	const [code, clientId, verifier] = ["code", "client_id", "code_verifier"].map((name) => form.get(name));
	if (!code || !clientId || !verifier) return refuse("invalid_request", "code, client_id and code_verifier are needed");
	const resource = form.get("resource");
	if (resource && !isOurs(resource, c.env.BASE_URL)) return refuse("invalid_target", `The resource is ${mcpAddress(c.env.BASE_URL)}`);
	const key = await redeem(c.env, code, { clientId, redirectUri: form.get("redirect_uri"), verifier });
	return key ? c.json({ access_token: key, token_type: "Bearer" }) : refuse("invalid_grant", "This code was used, is too old or belongs to another client. Sign in again");
});
