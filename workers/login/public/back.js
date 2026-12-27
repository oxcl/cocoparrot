/**
 * Where in the app the answer in [query] goes, or null when it isn't one. `state` starts with the id of the app that asked, and
 * only Coco's ids are gone to. What is passed on is of no use to anybody but that app, which alone knows the other half (PKCE).
 */
export function back(query) {
	const all = new URLSearchParams(query);
	const app = /^(com\.cocoparrot\.[a-z]+)\.[\w-]{16,64}$/.exec(all.get("state") ?? "")?.[1];
	if (!app || !(all.has("code") || all.has("error"))) return null;
	const kept = new URLSearchParams();
	for (const name of ["code", "state", "error", "error_description"]) if (all.has(name)) kept.set(name, all.get(name));
	return `${app}://cloudflare?${kept}`;
}
