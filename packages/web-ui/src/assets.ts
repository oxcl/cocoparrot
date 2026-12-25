import { Hono, type MiddlewareHandler } from "hono";
import { etag } from "hono/etag";
import { script } from "./client";
import { INTER, NEWSREADER } from "./fonts";
import { PARROT } from "./parrot";
import { stylesheet } from "./styles";
import { ICONS, type IconName } from "./icons";
import { NEUTRAL_INK, type Accent, type Look } from "./theme";

/**
 * The files every Coco page loads: `/coco.css` in the app's accent, `/coco.js`, `/icon.svg`
 * (the tab's icon: `mark` on the accent) and `/parrot.svg`. Mount it at the root,
 * before any sign-in middleware. With `look` "paper" also its two fonts.
 */
export function webAssets(accent: Accent, mark: IconName, look: Look = "blocks"): Hono {
	const css = stylesheet(accent, look);
	const app = new Hono();
	const file = (path: string, type: string, body: string) =>
		app.get(path, etag(), (c) => c.body(body, 200, { "Content-Type": type, "Cache-Control": "no-cache", "X-Content-Type-Options": "nosniff" }));
	file("/coco.css", "text/css; charset=utf-8", css);
	file("/coco.js", "text/javascript; charset=utf-8", script);
	file("/icon.svg", "image/svg+xml", tabIcon(accent, mark));
	file("/parrot.svg", "image/svg+xml", PARROT);
	if (look === "paper")
		for (const [name, font] of Object.entries({ inter: INTER, newsreader: NEWSREADER })) {
			const bytes = Uint8Array.from(atob(font), (ch) => ch.charCodeAt(0));
			app.get(`/${name}.woff2`, (c) => c.body(bytes, 200, { "Content-Type": "font/woff2", "Cache-Control": "public, max-age=2592000", "X-Content-Type-Options": "nosniff" }));
		}
	return app;
}

const tabIcon = (accent: Accent, mark: IconName) =>
	`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><rect width="32" height="32" rx="8" fill="${accent.fill}"/><g transform="translate(4 4)" fill="none" stroke="${NEUTRAL_INK}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${ICONS[mark].map((d) => `<path d="${d}"/>`).join("")}</g></svg>`;

/** Pages run only the app's own files: no inline script or style, nothing from elsewhere, never framed. */
const PAGE_CSP =
	"default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

export function pageHeaders(): MiddlewareHandler {
	return async (c, next) => {
		await next();
		c.res.headers.set("Content-Security-Policy", PAGE_CSP);
	};
}
