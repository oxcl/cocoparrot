// Requests to this site. The session lives in HttpOnly cookies, so this page never sees a token.

/** The server answered, and it was no. Any other error means that it couldn't be reached. */
export class ApiError extends Error {
	constructor(message, status, code) {
		super(message);
		Object.assign(this, { status, code });
	}
}

/** A request with JSON, or with the bytes of a file (`blob`). Signed out: to the sign-in page. An error status: an ApiError with the server's words. */
export async function api(path, { method = "GET", json, blob } = {}) {
	const r = await fetch(path, { method, headers: { "Content-Type": blob ? "application/octet-stream" : "application/json" }, body: blob ?? (json === undefined ? undefined : JSON.stringify(json)) });
	if (r.status === 401) {
		location.href = "/login.html";
		throw new ApiError("Signed out", 401);
	}
	if (!r.ok) {
		let text = await r.text(), code;
		try {
			const body = JSON.parse(text);
			text = body.message ?? body.error ?? text;
			code = body.code;
		} catch {
			// plain text
		}
		throw new ApiError(text || `HTTP ${r.status}`, r.status, code);
	}
	return r.json();
}

/** Something the person asked for: a failure is said in a toast. Resolves to whether it worked. */
export async function attempt(fn) {
	try {
		await fn();
		return true;
	} catch (e) {
		coco.toast(e.message, { error: true });
		return false;
	}
}

/** `<account>/<message>` as a path; a provider's ids may hold any character. */
export function messagePath(key) {
	const slash = key.indexOf("/");
	return `/api/messages/${key.slice(0, slash)}/${encodeURIComponent(key.slice(slash + 1))}`;
}

export const postMessage = (key, action, json) => api(`${messagePath(key)}/${action}`, { method: "POST", json });

// Opened messages are kept for the session.
const cache = new Map();
export function fetchMessage(key) {
	if (!cache.has(key)) {
		const p = api(messagePath(key));
		cache.set(key, p);
		p.catch(() => cache.delete(key));
		if (cache.size > 60) cache.delete(cache.keys().next().value);
	}
	return cache.get(key);
}
export const forgetMessage = (key) => cache.delete(key);
