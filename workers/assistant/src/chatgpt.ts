// The user's ChatGPT login: the device-code sign-in of OpenAI's Codex CLI (codex-rs/login), and keeping it fresh.
const ISSUER = "https://auth.openai.com";
/** The public OAuth client of the Codex CLI. */
const CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann";
const CODE_LIFETIME_MS = 15 * 60_000;
const REFRESH_BEFORE_MS = 5 * 60_000;

interface Tokens {
	access: string;
	refresh: string;
	accountId: string;
	expiresAt: number;
}
interface Pending {
	deviceAuthId: string;
	userCode: string;
	startedAt: number;
}
interface TokenAnswer {
	access_token?: string;
	refresh_token?: string;
	id_token?: string;
}

function claims(jwt: string): Record<string, unknown> {
	const part = jwt.split(".")[1] ?? "";
	return JSON.parse(atob(part.replace(/-/g, "+").replace(/_/g, "/")));
}

const post = (path: string, body: object) =>
	fetch(ISSUER + path, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });

/** What the user reads is short; what ChatGPT really said goes to the log. */
async function failed(what: string, r: Response): Promise<Error> {
	console.error("chatgpt", what, r.status, (await r.text()).slice(0, 500));
	return new Error(`${what}. Try again in a moment.`);
}

export class ChatGpt {
	#refreshing: Promise<Tokens> | undefined;

	constructor(private readonly storage: DurableObjectStorage) {}

	async connected(): Promise<boolean> {
		return (await this.storage.get("tokens")) !== undefined;
	}

	async disconnect(): Promise<void> {
		await this.storage.delete(["tokens", "pending"]);
	}

	/** Starts a sign-in: the user enters `userCode` at `url`, the app polls until it is approved. */
	async connect(): Promise<{ userCode: string; url: string; intervalSec: number }> {
		const r = await post("/api/accounts/deviceauth/usercode", { client_id: CLIENT_ID });
		if (!r.ok) throw await failed("ChatGPT didn't give a sign-in code", r);
		const j = await r.json<{ device_auth_id: string; user_code?: string; usercode?: string; interval?: string }>();
		const userCode = j.user_code ?? j.usercode ?? "";
		await this.storage.put<Pending>("pending", { deviceAuthId: j.device_auth_id, userCode, startedAt: Date.now() });
		return { userCode, url: `${ISSUER}/codex/device`, intervalSec: Math.max(Number(j.interval) || 5, 3) };
	}

	/** Asks once whether the code was approved, and stores the login if so. */
	async poll(): Promise<boolean> {
		const p = await this.storage.get<Pending>("pending");
		if (!p) return this.connected();
		if (Date.now() - p.startedAt > CODE_LIFETIME_MS) {
			await this.storage.delete("pending");
			throw new Error("The code expired. Get a new one.");
		}
		const r = await post("/api/accounts/deviceauth/token", { device_auth_id: p.deviceAuthId, user_code: p.userCode });
		if (r.status === 403 || r.status === 404) return false; // not approved yet
		if (!r.ok) throw await failed("ChatGPT refused the sign-in", r);
		const code = await r.json<{ authorization_code: string; code_verifier: string }>();
		await this.storage.delete("pending"); // works once
		const t = await fetch(`${ISSUER}/oauth/token`, {
			method: "POST",
			body: new URLSearchParams({
				grant_type: "authorization_code",
				client_id: CLIENT_ID,
				code: code.authorization_code,
				code_verifier: code.code_verifier,
				redirect_uri: `${ISSUER}/deviceauth/callback`,
			}),
		});
		if (!t.ok) throw await failed("ChatGPT refused the sign-in", t);
		await this.#save(await t.json());
		return true;
	}

	/** Headers of a call on the user's plan; undefined if ChatGPT must be connected first. `refused`: the `authorization` that ChatGPT didn't take,
	 *  which can happen long before its time is over. */
	async headers(refused?: string): Promise<Record<string, string> | undefined> {
		let t = await this.storage.get<Tokens>("tokens");
		if (!t) return undefined;
		if (t.expiresAt - Date.now() < REFRESH_BEFORE_MS || refused === `Bearer ${t.access}`) {
			// A refresh token works once: everyone who needs a fresh login waits for the same refresh.
			this.#refreshing ??= this.#refresh(t).finally(() => (this.#refreshing = undefined));
			t = await this.#refreshing;
		}
		return { authorization: `Bearer ${t.access}`, "chatgpt-account-id": t.accountId };
	}

	async #refresh(old: Tokens): Promise<Tokens> {
		const r = await post("/oauth/token", { client_id: CLIENT_ID, grant_type: "refresh_token", refresh_token: old.refresh });
		if (r.ok) return this.#save(await r.json(), old);
		// Refused for good: the app offers to connect again. Anything else may work the next time.
		if (r.status === 400 || r.status === 401) {
			await this.disconnect();
			throw new Error("The ChatGPT login ended. Connect it again.");
		}
		throw await failed("ChatGPT didn't renew the login", r);
	}

	async #save(j: TokenAnswer, old?: Tokens): Promise<Tokens> {
		const auth = j.id_token ? (claims(j.id_token)["https://api.openai.com/auth"] as { chatgpt_account_id?: string } | undefined) : undefined;
		const accountId = auth?.chatgpt_account_id ?? old?.accountId;
		const access = j.access_token ?? old?.access;
		const refresh = j.refresh_token ?? old?.refresh;
		if (!access || !refresh || !accountId) throw new Error("ChatGPT's answer has no usable login.");
		const t: Tokens = { access, refresh, accountId, expiresAt: Number(claims(access).exp) * 1000 };
		await this.storage.put("tokens", t);
		return t;
	}
}
