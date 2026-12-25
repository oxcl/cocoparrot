// Coco Mail on the web: plain modules, no framework, nothing from other sites. This file starts the page and keeps it
// up to date. Every node is built with coco.h, so mail only ever reaches the page as text.
import { api } from "./api.js";
import { compose } from "./compose.js";
import { reconnect } from "./connect.js";
import { clearPicked, loadList, refresh, wireList } from "./list.js";
import { goTo, loadAccounts, loadFolders, loadViews, renderNav } from "./nav.js";
import { closeMessage, showBlank } from "./reader.js";
import { initSearch } from "./search.js";
import { closeSettings, openSettings, signOut } from "./settings.js";
import { buildShell, closeDrawer, emptyState, errorLine, renderBanner, showList, spinner, ui } from "./shell.js";
import { can, isOwner, st } from "./state.js";

const { h } = coco;

/** What the server doesn't announce (a mail read on another device, a notice) is asked for this often, by a tab on screen. */
const CHECK_MS = 5 * 60_000;
/** A tab shown again sooner than this after the last check, with nothing announced meanwhile, is still up to date. */
const FRESH_MS = 60_000;
let checkedAt = 0;
let missed = false; // something was announced while the tab was hidden

/** Everything again: the accounts, the counts, the list and the notices. */
function check() {
	checkedAt = Date.now();
	missed = false;
	accountsChanged().catch(() => {});
	loadNotices();
}

/** Runs `update` for a tab on screen. A hidden one only keeps the count in its title right and checks when it is shown. */
function changed(update) {
	if (!document.hidden) return update();
	missed = true;
	loadViews();
}

/** Accounts again; a list of another account is opened anew, else it only takes over what changed. */
async function accountsChanged() {
	const before = st.accounts.map((a) => a.id).join();
	await loadAccounts();
	renderNav();
	await loadList(before !== st.accounts.map((a) => a.id).join());
}

/** Server events: something changed in a mailbox or in the accounts. */
function connect() {
	const ws = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`);
	const beat = setInterval(() => ws.readyState === 1 && ws.send("ping"), 30_000);
	ws.onopen = () => {
		st.live = true;
		renderNav();
	};
	ws.onclose = () => {
		clearInterval(beat);
		st.live = false;
		renderNav();
		setTimeout(() => {
			connect();
			changed(refresh); // catch up with what the gap held
		}, 3000);
	};
	ws.onmessage = (e) => {
		if (e.data === "pong") return;
		const m = JSON.parse(e.data);
		changed(() => {
			if (m.type === "accounts") accountsChanged().catch(() => {});
			else if (st.tier || m.accountId === st.account) refresh();
			else loadViews();
		});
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
	checkedAt = Date.now();
	setInterval(() => document.hidden || check(), CHECK_MS);
	document.addEventListener("visibilitychange", () => {
		if (!document.hidden && (missed || Date.now() - checkedAt > FRESH_MS)) check();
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
