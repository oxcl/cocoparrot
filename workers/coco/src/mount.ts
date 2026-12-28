// An app's pages and API are written for an address of their own: every link in them starts at "/". Here they answer below a path,
// "/mail": the path is taken off what comes in and put in front of what goes out, so that no app has to know about it.

/** Attributes with an address in them. */
const LINKS = ["href", "src", "action", "formaction", "data-changes"];

const isOwnPath = (path: string) => /^\/(?![/\\])/.test(path);

/** Answers with `answer`, which sees the address without `base`. With no `base` ("") the app has a domain of its own. */
export async function mounted(request: Request, base: string, answer: (request: Request) => Response | Promise<Response>): Promise<Response> {
	if (!base) return answer(request);
	const url = new URL(request.url);
	const outside = url.origin;
	url.pathname = url.pathname.slice(base.length) || "/";
	const res = await answer(new Request(url, request));
	if (res.status === 101) return res;

	const headers = new Headers(res.headers);
	const to = headers.get("Location");
	if (to !== null) headers.set("Location", moved(to, base, outside));
	const cookies = res.headers.getSetCookie();
	if (cookies.length) {
		headers.delete("Set-Cookie");
		// Two apps' cookies have the same names: each gets only its own.
		for (const cookie of cookies) headers.append("Set-Cookie", cookie.replace(/(;\s*Path=)(\/[^;]*)/i, (_, name, path) => `${name}${base}${path === "/" ? "" : path}`));
	}
	const changed = new Response(res.body, { status: res.status, statusText: res.statusText, headers });
	if (!res.body || !headers.get("Content-Type")?.startsWith("text/html")) return changed;
	return new HTMLRewriter()
		.on("*", {
			element(el) {
				// For scripts: fetch(root + "/api/…").
				if (el.tagName === "html") el.setAttribute("data-root", base);
				for (const name of LINKS) {
					const value = el.getAttribute(name);
					if (value !== null && isOwnPath(value)) el.setAttribute(name, base + value);
				}
			},
		})
		.transform(changed);
}

/** Where a redirect goes: a path of the app, or its whole address without the path it is under. */
function moved(to: string, base: string, outside: string): string {
	if (isOwnPath(to)) return base + to;
	if (!URL.canParse(to)) return to;
	const url = new URL(to);
	if (url.origin !== outside || url.pathname === base || url.pathname.startsWith(`${base}/`)) return to;
	url.pathname = base + url.pathname;
	return url.href;
}
