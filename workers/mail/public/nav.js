// The sidebar: compose, Smart or Accounts, the views with their counts, and what is opened from it.
import { api } from "./api.js";
import { reconnect } from "./connect.js";
import { loadList } from "./list.js";
import { clearSearch } from "./search.js";
import { closeDrawer, goBack, renderBanner, showList, ui } from "./shell.js";
import { accountById, commonLabel, DEFAULT_FOLDERS, foldersOf, st, tierTint } from "./state.js";
import { showBlank } from "./reader.js";

const { h, icon } = coco;

/** Opens a list: `where` is { tier } for a view over every account, or { account, label } / { account, nat } for a folder. */
export function goTo(where) {
	clearSearch();
	closeDrawer();
	Object.assign(st, { tier: null, nat: null, next: null, label: "INBOX", sel: null }, where);
	st.picked.clear();
	goBack(() => {});
	showList();
	showBlank();
	renderNav();
	return loadList(true);
}

export function showAccount(account) {
	st.mode = localStorage.mode = "raw";
	st.open.add(account);
	loadFolders(account);
	return goTo({ account });
}

export async function loadFolders(account) {
	if (st.folders[account]) return;
	try {
		st.folders[account] = (await api(`/api/accounts/${account}/folders`)).folders;
		renderNav();
	} catch {
		// the usual six stay
	}
}

export async function loadViews() {
	try {
		st.views = await api("/api/views");
		st.tiers = st.views.tiers;
	} catch {
		return; // counts are cosmetic: the last ones stay
	}
	renderNav();
}

/** What the list on screen is called, and how many unread it has. */
export function listTitle() {
	if (st.tier) {
		const v = st.views?.groups.flatMap((g) => g.views).find((x) => x.id === st.tier);
		return { name: v?.name ?? "Mail", unread: v?.unread ?? 0 };
	}
	const folders = foldersOf(st.account);
	const f = folders.find((x) => (st.nat ? x.id === st.nat : commonLabel(x) === st.label)) ?? DEFAULT_FOLDERS.find((x) => x.label === st.label);
	return { name: f?.name.split("/").at(-1) ?? "Mail", unread: f?.unread ?? 0, account: accountById(st.account)?.email };
}

const VIEW_ICONS = { inbox: "inbox", unread: "unread", STARRED: "star", all: "mail", archive: "archive", ARCHIVE: "archive", INBOX: "inbox", SENT: "send", DRAFT: "draft", SPAM: "spam", TRASH: "trash" };

const navItem = ({ mark, label, count, on, depth = 0, run, keep }) => {
	const b = h(
		"button",
		{ type: "button", class: "nav-item", "aria-current": on ? "page" : null, "data-keep-nav": keep, onclick: run },
		mark,
		h("span", {}, label),
		count ? h("span", { class: "count" }, count) : null,
	);
	if (depth) b.style.paddingInlineStart = `${0.75 + depth}rem`;
	return b;
};
const dot = (tint) => h("span", { class: `dot tint-${tint}`, "aria-hidden": "true" });

const smartGroups = () =>
	(st.views?.groups ?? []).map((g) =>
		h(
			"div",
			{ class: "nav-group" },
			g.name ? h("h3", {}, g.name) : null,
			g.views.map((v) => navItem({ mark: v.tier ? dot(tierTint(v.id)) : icon(VIEW_ICONS[v.id] ?? "tag"), label: v.name, count: v.unread, on: !st.q && st.tier === v.id, run: () => goTo({ tier: v.id }) })),
		),
	);

function folderItems(account) {
	return foldersOf(account).map((f) => {
		const own = commonLabel(f);
		const parts = f.name.split("/");
		return navItem({
			mark: f.kind === "label" || f.kind === "category" ? dot(coco.tint(f.name)) : icon(VIEW_ICONS[f.label] ?? "folder"),
			label: parts.at(-1),
			count: f.unread,
			on: !st.q && !st.tier && st.account === account && (own ? !st.nat && st.label === own : st.nat === f.id),
			depth: parts.length,
			run: () => goTo(own ? { account, label: own } : { account, nat: f.id }),
		});
	});
}

const accountGroups = () => [
	h(
		"div",
		{ class: "nav-group" },
		st.accounts.map((a) => {
			const open = st.open.has(a.id);
			const item = navItem({
				mark: icon(a.status !== "ok" ? "alert" : open ? "expand" : "next"),
				label: a.email,
				keep: true,
				run: () => {
					if (!st.open.delete(a.id)) {
						st.open.add(a.id);
						loadFolders(a.id);
					}
					renderNav();
				},
			});
			item.setAttribute("aria-expanded", String(open));
			item.dataset.id = `account-${a.id}`;
			return [item, open ? folderItems(a.id) : null];
		}),
	),
];

function setMode(mode) {
	st.mode = localStorage.mode = mode;
	if (mode === "raw" && st.account && !st.open.size) {
		st.open.add(st.account);
		loadFolders(st.account);
	}
	renderNav();
}

export function renderNav() {
	const modeButton = (mode, label) =>
		h("button", { type: "button", "aria-pressed": String(st.mode === mode), "data-keep-nav": true, "data-id": `mode-${mode}`, onclick: () => setMode(mode) }, label);
	const focused = ui.nav.contains(document.activeElement) ? [...ui.nav.querySelectorAll("button")].indexOf(document.activeElement) : -1;
	ui.nav.replaceChildren(
		h("div", { class: "segmented", role: "group", "aria-label": "Sidebar shows" }, modeButton("smart", "Smart"), modeButton("raw", "Accounts")),
		...(st.mode === "smart" ? smartGroups() : accountGroups()),
	);
	if (focused >= 0) ui.nav.querySelectorAll("button")[focused]?.focus();
	const shown = [...ui.tabs.querySelectorAll("[data-view]")];
	const here = shown.find((b) => b.dataset.view === st.tier) ?? shown.at(-1); // any other list was opened from the folders
	for (const b of shown) b.toggleAttribute("aria-current", b === here);
	ui.live.replaceChildren(h("span", { class: st.live ? "dot tint-0" : "dot hollow tint-3", "aria-hidden": "true" }), st.live ? "Live" : "Reconnecting…");
	const unread = st.views?.groups[0]?.views[0]?.unread;
	document.title = unread ? `(${unread}) Coco Mail` : "Coco Mail";
}

export async function loadAccounts() {
	st.accounts = await api("/api/accounts");
	if (!accountById(st.account)) st.account = st.accounts[0]?.id ?? null;
	await loadViews();
	renderBanner(reconnect);
}
