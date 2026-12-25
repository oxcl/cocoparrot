/** A failure with an HTTP status and a stable snake_case code. HTTP routes turn it into JSON, RPC into an AuthError. */
export class AuthFailure extends Error {
	constructor(
		readonly status: number,
		readonly code: string,
		message?: string,
		readonly extra: Record<string, unknown> = {},
	) {
		super(message ?? code);
	}
	get hasMessage() {
		return this.message !== this.code;
	}
}

export const badRequest = (message: string, code = "invalid_request") => new AuthFailure(400, code, message);
export const unauthenticated = () => new AuthFailure(401, "unauthenticated");
export const forbidden = (message = "Not allowed.") => new AuthFailure(403, "forbidden", message);
export const notFound = (message = "Not found.") => new AuthFailure(404, "not_found", message);
