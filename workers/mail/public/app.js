// Coco Mail on the web: plain modules, no framework, nothing from other sites. This file starts the page and keeps it
// up to date. Every node is built with coco.h, so mail only ever reaches the page as text.
import { api } from "./api.js";
import { compose, openDraftId } from "./compose.js";
import { reconnect } from "./connect.js";
import { flushDrafts } from "./drafts.js";
import { clearPicked, loadList, refresh, refreshDrafts, wireList } from "./list.js";
import { goTo, loadAccounts, loadFolders, loadViews, renderNav } from "./nav.js";
import { closeMessage, refreshConversation, showBlank } from "./reader.js";
import { initSearch } from "./search.js";
import { closeSettings, openSettings, signOut } from "./settings.js";
import { buildShell, closeDrawer, emptyState, errorLine, renderBanner, showList, spinner, ui } from "./shell.js";
import { can, isOwner, st } from "./state.js";

const { h } = coco;

/** Accounts again; a list of another account is opened anew, else it only takes over what changed. */
async function accountsChanged() {
	const before = st.accounts.map((a) => a.id).join();
	await loadAccounts();
	renderNav();
	await loadList(before !== st.accounts.map((a) => a.id).join());
}

// ---------- staying up to date: the server says when something changed, so nothing is asked for in between ----------

/** Events this close together (several mails archived at once) are answered with one refresh. */
const GATHER_MS = 80;
/** A tab shown again checks everything, unless it did so this recently. */
const FRESH_MS = 60_000;
const BEAT_MS = 30_000;

let checkedAt = 0;
let missed = false; // something changed while the tab was hidden
let updating = false;
const changed = new Set(); // what the next refresh is for: "all", "drafts", or the ids of accounts

/** One refresh at a time, so an older answer never comes after a newer one; what changes meanwhile gets the next. */
async function update(what) {
	changed.add(what);
	if (updating) return;
	updating = true;
	while (changed.size) {
		await new Promise((r) => setTimeout(r, GATHER_MS));
		const now = new Set(changed);
		changed.clear();
		try {
			if (document.hidden) {
				missed = true;
				await loadViews(); // the count in the tab's title
			} else if (now.has("all")) {
				checkedAt = Date.now();
				missed = false;
				await Promise.all([accountsChanged(), loadNotices(), can("send") && flushDrafts(openDraftId()), refreshConversation()]);
			} else {
				if (now.delete("drafts")) await refreshDrafts();
				if (now.size) await Promise.all([st.tier || now.has(st.account) ? refresh() : loadViews(), refreshConversation(now)]);
			}
		} catch {
			// offline: the socket closes too, and everything is asked for when it opens again
		}
	}
	updating = false;
}

/** The server's events. A connection that has died without a word (a laptop that slept) is noticed by its missing "pong". */
function connect() {
	const ws = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`);
	let waiting = false, over = false;
	const beat = setInterval(() => {
		if (ws.readyState !== 1) return;
		if (waiting) return end();
		waiting = true;
		ws.send("ping");
	}, BEAT_MS);
	const end = () => {
		if (over) return;
		over = true;
		clearInterval(beat);
		ws.close();
		st.live = false;
		renderNav();
		setTimeout(connect, 3000);
	};
	ws.onopen = () => {
		st.live = true;
		renderNav();
		update("all"); // what happened before it was open
	};
	ws.onclose = end;
	ws.onmessage = (e) => {
		waiting = false;
		if (e.data === "pong" || over) return;
		const m = JSON.parse(e.data);
		update(m.type === "accounts" ? "all" : m.type === "drafts" ? "drafts" : m.accountId);
	};
}

async function loadNotices() {
	if (!isOwner()) return;
	try {
		st.notices = await api("/api/notices");
		renderBanner(reconnect);
	} catch {
		// next time
	}
}

async function start() {
	const root = document.getElementById("app");
	root.replaceChildren(spinner());
	st.me = await api("/api/me");
	buildShell({
		onSettings: () => {
			closeDrawer();
			openSettings();
		},
		onSignOut: signOut,
		onView: (tier) => goTo({ tier }),
		onBack: () => (ui.page.hidden ? closeMessage() : closeSettings()),
	});
	ui.compose.hidden = ui.topCompose.hidden = !can("send");
	ui.tabCompose.hidden = !can("send");
	ui.compose.onclick = ui.topCompose.onclick = ui.tabCompose.onclick = () => {
		closeDrawer();
		compose();
	};
	initSearch();
	wireList();
	showList();
	showBlank();
	await loadAccounts();
	if (st.mode === "raw" && st.account) {
		st.open.add(st.account);
		loadFolders(st.account);
	} else st.tier = "inbox";
	renderNav();
	loadList();
	connect();
	loadNotices();
	if (can("send")) flushDrafts();
	checkedAt = Date.now();
	addEventListener("online", () => can("send") && flushDrafts(openDraftId()));
	document.addEventListener("visibilitychange", () => {
		if (!document.hidden && (missed || Date.now() - checkedAt > FRESH_MS)) update("all");
	});
}

// Escape ends a selection before anything else it would close.
window.addEventListener(
	"keydown",
	(e) => {
		if (e.key !== "Escape" || !st.picked.size || document.querySelector("dialog[open], details.menu[open]")) return;
		e.stopPropagation();
		clearPicked();
	},
	true,
);

start().catch((e) =>
	document.getElementById("app").replaceChildren(emptyState("Coco Mail didn't load.", errorLine(e.message), h("a", { class: "btn", href: "/" }, "Try again"))),
);
