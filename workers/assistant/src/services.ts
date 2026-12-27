// The services on the user's own accounts that take a key.
export const SERVICES = ["elevenlabs", "deepseek"] as const;
export type Service = (typeof SERVICES)[number];
export type Keys = Partial<Record<Service, string>>;

const ELEVENLABS = "https://api.elevenlabs.io/v1";
export const DEEPSEEK = "https://api.deepseek.com";
/** Where the page itself streams the microphone to (public/live.js), and gets the voice from (public/speak.js). */
export const LIVE_HOST = "wss://api.elevenlabs.io";

/** Whether the service takes this key. */
export async function isKey(service: Service, key: string): Promise<boolean> {
	const signal = AbortSignal.timeout(10_000);
	const r = service === "deepseek" ? await fetch(`${DEEPSEEK}/models`, { headers: { authorization: `Bearer ${key}` }, signal }) : await fetch(`${ELEVENLABS}/user`, { headers: { "xi-api-key": key }, signal });
	const answer = await r.text();
	if (r.ok) return true;
	// A key that may only write down speech is refused here, and good.
	if (service === "elevenlabs" && answer.includes("missing_permissions")) return true;
	if (r.status === 401 || r.status === 403) return false;
	throw new Error(`${service} answered ${r.status}`);
}

/** Lets the page open one connection to ElevenLabs without knowing the key: to have speech written down, or text spoken. */
export async function passFor(key: string, use: "realtime_scribe" | "ttd_websocket"): Promise<string> {
	const r = await fetch(`${ELEVENLABS}/single-use-token/${use}`, { method: "POST", headers: { "xi-api-key": key }, signal: AbortSignal.timeout(10_000) });
	const { token, detail } = await r.json<{ token?: string; detail?: { message?: string; status?: string } }>().catch(() => ({ token: undefined, detail: undefined }));
	if (!r.ok || !token) throw new Error(detail?.message ? `${detail.message} (${use}, ${detail.status ?? r.status})` : `ElevenLabs answered ${r.status}`);
	return token;
}

/** Whose account something is asked on: the headers that say so, and for a login that can end, how to get new ones. */
export interface Login {
	headers: Record<string, string>;
	renew?: () => Promise<Record<string, string>>;
}
/** Asks with the login, and once more with a new one if it is refused. */
export async function askWith(login: Login, ask: (headers: Record<string, string>) => Promise<Response>): Promise<Response> {
	const r = await ask(login.headers);
	if (r.status !== 401 || !login.renew) return r;
	login.headers = await login.renew();
	return ask(login.headers);
}
export const notConnected = (): never => {
	throw new Error("The ChatGPT login ended. Connect it again.");
};
