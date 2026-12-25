// What is on screen and what the server said last. Every module reads and changes `st`.

export const st = {
	me: null, // GET /api/me
	accounts: [],
	views: null, // GET /api/views: { groups, tiers }
	tiers: [], // [{ id, name }], never written down here
	folders: {}, // by account id, once loaded
	notices: [],
	drafts: [], // what is being written, on any device: GET /api/drafts
	mode: localStorage.mode || "smart", // "smart": the server's views over every account; "raw": one account's folders
	open: new Set(), // accounts unfolded in the sidebar
	// The list: a view (tier), or an account with a label or one of its own folders (nat).
	tier: null,
	account: null,
	label: "INBOX",
	nat: null,
	rows: [],
	hasMore: false,
	next: null, // cursor of a folder of the account's own
	loading: false,
	loadingMore: false,
	error: "",
	gen: 0, // goes up when the list starts over; an answer for an older list is dropped
	sel: null, // key of the message that is open, or about to be
	picked: new Set(), // keys of the selected rows
	q: null, // the search on screen: { typed, query, container }, the words, what they and the filters ask for, and where
	ai: null, // Search with AI (agent.js): { state: "running" | "done" | "failed", hits, … }
	pending: 0, // answers the search is still waiting for
	searchNext: null,
	before: null, // the list the search covers
	live: false,
	synced: new Set(),
};

export const keyOf = (m) => `${m.account_id}/${m.id}`;
export const accountById = (id) => st.accounts.find((a) => a.id === id);
export const isOwner = () => st.me.kind === "owner";
export const can = (scope) => isOwner() || st.me.scopes.includes(scope);

/** The colour of each tier, most to least important: red, orange, blue, teal, amber, purple. */
const TIER_TINT = { urgent: 1, important: 6, normal: 2, updates: 5, noise: 3, disposable: 4 };
export const tierTint = (id) => TIER_TINT[id] ?? 0;
export const tierName = (id) => st.tiers.find((t) => t.id === id)?.name ?? id;

/** Every account's folders until its own are known. */
export const DEFAULT_FOLDERS = [["INBOX", "Inbox"], ["STARRED", "Starred"], ["SENT", "Sent"], ["DRAFT", "Drafts"], ["SPAM", "Spam"], ["TRASH", "Trash"]].map(
	([id, name]) => ({ id, name, label: id, kind: "system" }),
);
export const foldersOf = (account) => st.folders[account] ?? DEFAULT_FOLDERS;
/** A folder that is one of the labels every list knows; the others are browsed by their own id. */
export const commonLabel = (folder) => (folder.label && !folder.native ? folder.label : null);
