// A model for tests: replaces global fetch, answers like the provider and remembers what it was asked.
import { beforeEach, afterEach, vi } from "vitest";

export interface Entry {
	i: number;
	text: string;
}

export const completion = (content: string) => Response.json({ choices: [{ message: { content } }] });

/** The numbered texts of a request to the provider. */
export function sentTexts(init: RequestInit | undefined): Entry[] {
	const user = JSON.parse(init!.body as string).messages[1].content as string;
	return JSON.parse(user.slice(user.indexOf("\nTexts:\n") + 8));
}

export const answering =
	(translate: (text: string) => string, from = "hy") =>
	async (_url: unknown, init?: RequestInit) =>
		completion(JSON.stringify(sentTexts(init).map(({ i, text }) => ({ i, from, text: translate(text) }))));

/** Keeps the markers where they are. */
export const quoted = (text: string) => `«${text}»`;

export const model = {
	fetch: vi.fn(answering(quoted)),
	/** Every text sent since the last reset, in order. */
	texts: () => model.fetch.mock.calls.flatMap(([, init]) => sentTexts(init).map((t) => t.text)),
	calls: () => model.fetch.mock.calls.length,
};

/** Installs the model for every test of a file. */
export function useModel() {
	beforeEach(() => {
		model.fetch.mockReset();
		model.fetch.mockImplementation(answering(quoted));
		vi.stubGlobal("fetch", model.fetch);
	});
	afterEach(() => vi.unstubAllGlobals());
}
