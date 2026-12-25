// The files every page needs, served by the app's own worker: its Content-Security-Policy allows no other place. They are
// part of the worker's bundle, and their address holds a hash of what is in them, so a browser never shows an old one.
import type { Handler } from "hono";
import type { IconName } from "../icons";
import type { Accent } from "../theme";
import { FONTS } from "../fonts";
import { script } from "./client";
import { stylesheet } from "./styles";

/** What makes a web app this one. */
export interface Brand {
	/** "Coco Jobs" */
	name: string;
	accent: Accent;
	/** The plain line drawing beside its name. */
	mark: IconName;
	/** Its icon, from the app's own public files: a small one for the browser, 192 px for a phone's home screen. */
	favicon: string;
	icon: string;
}

export interface WebUi extends Brand {
	/** The address of one of the shared files. */
	href: (file: "coco.css" | "coco.js") => string;
	/** Answers them all, to everyone: `web.get(UI_PATH, ui.serve)`, before anything that asks who it is. */
	serve: Handler;
}

export const UI_PATH = "/ui/:version/:file";

/** Allows the worker's own files and nothing else. For `cocoSecureHeaders` of @coco/worker-kit. */
export const CONTENT_SECURITY_POLICY = {
	defaultSrc: ["'none'"],
	scriptSrc: ["'self'"],
	styleSrc: ["'self'"],
	imgSrc: ["'self'"],
	fontSrc: ["'self'"],
	connectSrc: ["'self'"],
	formAction: ["'self'"],
	baseUri: ["'none'"],
	frameAncestors: ["'none'"],
};

/** FNV-1a over everything: not a secret, only different when something changed. */
function hashOf(parts: readonly string[]): string {
	let h = 0x811c9dc5;
	for (const part of parts) {
		for (const byte of new TextEncoder().encode(part)) h = Math.imul(h ^ byte, 0x01000193);
	}
	return (h >>> 0).toString(36);
}

export function webUi(brand: Brand): WebUi {
	const files: Record<string, { type: string; body: string | Uint8Array<ArrayBuffer> }> = {
		"coco.css": { type: "text/css; charset=utf-8", body: stylesheet(brand.accent) },
		"coco.js": { type: "text/javascript; charset=utf-8", body: script },
		...Object.fromEntries(Object.entries(FONTS).map(([name, body]) => [name, { type: "font/woff2", body }])),
	};
	const version = hashOf(Object.values(files).map((f) => (typeof f.body === "string" ? f.body : String(f.body.length))));
	return {
		...brand,
		href: (file) => `/ui/${version}/${file}`,
		serve: (c) => {
			const { version: asked, file } = c.req.param() as { version: string; file: string };
			if (!Object.hasOwn(files, file)) return c.notFound();
			const { type, body } = files[file];
			// A page from before the last deploy asks for the old address: it gets what there is now, but may not keep it.
			return c.body(body, 200, { "Content-Type": type, "Cache-Control": asked === version ? "public, max-age=31536000, immutable" : "no-cache" });
		},
	};
}
