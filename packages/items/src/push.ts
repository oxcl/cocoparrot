import type { CocoItem } from "./item";

/**
 * Push payloads (FCM data messages: every value a string), the same for every app (docs/SHARED.md §5). The phone's
 * `core:push` reads `kind` and builds the notification itself.
 */

/** FCM caps a data message at 4 KB: a preview never needs more than this much text. */
export const PUSH_SNIPPET_MAX = 1000;

/**
 * A new item to notify about. With `preview` false the content (title, who, snippet) stays off the wire; `item.data`
 * is always sent, so it must carry ids and flags only, never the content itself.
 */
export function itemPush(item: CocoItem, opts: { preview: boolean }): Record<string, string> {
	const data: Record<string, string> = {
		kind: "item",
		app: item.app,
		id: item.id,
		container: item.container,
		containerName: item.containerName,
		thread: item.thread,
		date: String(item.date),
		unread: String(item.unread),
		data: JSON.stringify(item.data),
	};
	if (opts.preview) {
		data.title = item.title;
		data.who = item.who;
		data.snippet = item.snippet.slice(0, PUSH_SNIPPET_MAX);
	}
	return data;
}

/** Something changed elsewhere (another phone, the web): refresh. */
export function syncPush(app: string): Record<string, string> {
	return { kind: "sync", app };
}

/** A notice for the person (e.g. mail's storage warning), shown as a plain notification. */
export function noticePush(app: string, notice: string, message: string): Record<string, string> {
	return { kind: "notice", app, notice, message };
}
