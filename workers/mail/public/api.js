// Requests to this site. The session lives in HttpOnly cookies, so this page never sees a token.

/** A JSON request. Signed out: to the sign-in page. An error status: an Error with the server's words. */
export async function api(path, { method = "GET", json } = {}) {
	const r = await fetch(path, { method, headers: { "Content-Type": "application/json" }, body: json === undefined ? undefined : JSON.stringify(json) });
	if (r.status === 401) {
		location.href = "/login.html";
		throw new Error("Signed out");
	}
	if (!r.ok) {
		let text = await r.text();
		try {
			const body = JSON.parse(text);
			text = body.message ?? body.error ?? text;
		} catch {
			// plain text
		}
		throw new Error(text || `HTTP ${r.status}`);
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
