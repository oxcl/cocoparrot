/**
 * Hono glue every Coco worker uses: JSON errors, security headers, `no-store`, JSON bodies with a size limit,
 * and query-string number parsing.
 */
import type { Context, ErrorHandler, MiddlewareHandler, NotFoundHandler } from "hono";
import { HTTPException } from "hono/http-exception";
import { secureHeaders } from "hono/secure-headers";
import type { ContentfulStatusCode } from "hono/utils/http-status";

/** An error whose message is safe to show to the caller, answered as `{ error: message }` with `status`. */
export class HttpError extends Error {
	constructor(
		readonly status: ContentfulStatusCode,
		message: string,
	) {
		super(message);
		this.name = "HttpError";
	}
}

export interface ErrorHandlerOptions {
	/**
	 * Put the message of unexpected errors into the 500 response instead of "Internal server error".
	 * Only for products whose clients already depend on it; it can leak internals.
	 */
	exposeInternalErrors?: boolean;
	/** Where unexpected errors are logged (default `console.error`). */
	log?: (err: unknown, c: Context) => void;
}

/**
 * `app.onError(jsonErrorHandler())`: {@link HttpError} → `{ error }` with its status, Hono's `HTTPException` → its
 * own response, anything else → logged and `500 { error: "Internal server error" }`.
 */
export function jsonErrorHandler(options: ErrorHandlerOptions = {}): ErrorHandler {
	const log = options.log ?? ((err, c) => console.error("unhandled", c.req.method, c.req.path, err));
	return (err, c) => {
		if (err instanceof HttpError) return c.json({ error: err.message }, err.status);
		if (err instanceof HTTPException) return err.getResponse();
		log(err, c);
		const message = options.exposeInternalErrors ? String((err as Error)?.message ?? err) : "Internal server error";
		return c.json({ error: message }, 500);
	};
}

/** `app.notFound(jsonNotFound)`: `404 { error: "Not found" }`. */
export const jsonNotFound: NotFoundHandler = (c) => c.json({ error: "Not found" }, 404);

/**
 * Hono's `secureHeaders` with the suite's defaults; pass overrides per route. Other sites never get a referrer. Our own
 * pages do: with `no-referrer` browsers send `Origin: null` with a form, which `cocoAuth` refuses as cross-site.
 */
export function cocoSecureHeaders(overrides: Parameters<typeof secureHeaders>[0] = {}): MiddlewareHandler {
	return secureHeaders({ referrerPolicy: "same-origin", ...overrides });
}

/** Marks responses `Cache-Control: no-store` (authenticated or secret-bearing responses), unless a handler set its own. */
export function noStore(): MiddlewareHandler {
	return async (c, next) => {
		await next();
		if (!c.res.headers.has("cache-control")) c.res.headers.set("cache-control", "no-store");
	};
}

export const DEFAULT_JSON_LIMIT = 1024 * 1024;

/**
 * Reads the request body as a JSON object. Throws {@link HttpError} 413 when it is larger than `maxBytes`
 * (default 1 MiB) and 400 when it is not a JSON object.
 */
export async function readJsonObject<T extends object = Record<string, unknown>>(
	c: Context,
	options: { maxBytes?: number } = {},
): Promise<T> {
	const max = options.maxBytes ?? DEFAULT_JSON_LIMIT;
	const declared = Number(c.req.header("content-length"));
	if (Number.isFinite(declared) && declared > max) throw new HttpError(413, "Request body too large");
	const text = await c.req.text().catch(() => "");
	if (new TextEncoder().encode(text).length > max) throw new HttpError(413, "Request body too large");
	let value: unknown;
	try {
		value = JSON.parse(text);
	} catch {
		throw new HttpError(400, "Expected a JSON object");
	}
	if (!value || typeof value !== "object" || Array.isArray(value)) throw new HttpError(400, "Expected a JSON object");
	return value as T;
}

/** A non-negative integer query/path value, or undefined ("12" → 12; "", "-1", "1.5", "x" → undefined). */
export function intParam(value: string | undefined | null): number | undefined {
	return value != null && /^\d+$/.test(value) ? Number(value) : undefined;
}

/** A page size: `value` (if a positive number) clamped to [1, max], else `fallback`. */
export function clampLimit(value: string | number | undefined | null, fallback: number, max: number): number {
	const n = Number(value ?? fallback);
	return Math.min(Math.max(Number.isFinite(n) && n > 0 ? Math.floor(n) : fallback, 1), max);
}
