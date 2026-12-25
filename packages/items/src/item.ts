/**
 * The one envelope every shared engine passes around: search hits, cached rows, push payloads, notifications and Peek
 * (docs/SHARED.md §1). The Kotlin twin is `core:items` CocoItem.kt.
 */
export interface CocoItem {
	/** The product: "mail", "sms"; later apps add theirs. */
	app: string;
	/** Unique within the app (mail "<accountId>:<messageId>", sms "<deviceId>:<localId>"). */
	id: string;
	/** mail: account id; sms: line id. */
	container: string;
	/** mail: account email; sms: line name. */
	containerName: string;
	/** mail: "<accountId>:<threadId>"; sms: the conversation id. */
	thread: string;
	/** Epoch ms. */
	date: number;
	/** mail: subject; sms: the other party's address. */
	title: string;
	/** mail: sender as written; sms: the other party's address. */
	who: string;
	/** mail: snippet; sms: the whole body. */
	snippet: string;
	unread: boolean;
	fromMe: boolean;
	/** The app's own fields. */
	data: Record<string, unknown>;
}

/** Answer of `GET <base>/search` (docs/SHARED.md §3). */
export interface SearchResponse {
	q: string;
	tier: SearchTier;
	items: CocoItem[];
	next: string | null;
}

/** The server-side tiers of the search ladder (`device` runs on the phone). */
export type SearchTier = "index" | "upstream";
