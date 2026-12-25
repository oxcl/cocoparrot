// The list of messages: pages of it, its rows, selecting several and what can be done with them.
import { aiButton, aiOffered, aiPreview } from "./agent.js";
import { api, attempt, fetchMessage, forgetMessage, postMessage } from "./api.js";
import { compose } from "./compose.js";
import { dayGroup, rowTime, timeElement } from "./dates.js";
import { draftsHere, loadDrafts } from "./drafts.js";
import { filterChips } from "./filters.js";
import { listTitle, loadViews } from "./nav.js";
import { everyone, senderName } from "./people.js";
import { closeMessage, openMessage } from "./reader.js";
import { leaveSearch, searchAgain, searchMore, showNormal } from "./search.js";
import { connectButtons } from "./connect.js";
import { allDone, emptyState, iconButton, spinner, ui } from "./shell.js";
import { accountById, can, keyOf, st, tierName, tierTint } from "./state.js";

const { h, icon } = coco;

const listUrl = (before) => {
	const from = before ? encodeURIComponent(before) : "";
	if (st.nat) return `/api/accounts/${st.account}/folders/${encodeURIComponent(st.nat)}/messages?limit=30${from && `&cursor=${from}`}`;
	const list = st.tier ? `/api/inbox?view=${encodeURIComponent(st.tier)}` : `/api/messages?account=${st.account}&label=${encodeURIComponent(st.label)}`;
	return `${list}&limit=30${from && `&before=${from}`}`;
};

/** A page from the server; rows of one account's list don't name it, so it is noted on them. */
async function fetchPage(before) {
	const account = st.account;
	const page = await api(listUrl(before));
	for (const m of page.items) m.account_id ??= account;
	return page;
}

/** fresh: the list starts over (another folder). Otherwise page 1 is laid over what is loaded (live updates). */
export async function loadList(fresh = true) {
	if (st.q) return renderList(); // a search is on screen: the sidebar clears it first
	if (st.nat && !fresh) return; // an account's own folders are browsed live, page by page
	if (!st.account && !st.tier) return renderList();
	const gen = fresh ? ++st.gen : st.gen;
	if (fresh) {
		Object.assign(st, { rows: [], hasMore: false, error: "", loading: true });
		st.picked.clear();
		renderList();
		ui.scroller.scrollTop = 0;
		if ([st.tier, st.label].includes("DRAFT")) loadDrafts();
		poll();
	}
	let page;
	try {
		page = await fetchPage();
	} catch (e) {
		if (gen === st.gen && fresh) {
			Object.assign(st, { loading: false, error: e.message });
			renderList();
		}
		return;
	}
	if (gen !== st.gen) return; // another folder was opened meanwhile
	st.loading = false;
	if (st.nat) st.next = page.next;
	if (fresh) {
		st.rows = page.items;
		st.hasMore = page.hasMore;
	} else {
		// Page 1 is the truth down to its last message: what it no longer has is gone, except the one being read.
		const newer = new Set(page.items.map(keyOf));
		const end = page.hasMore ? page.items.at(-1).internal_date : 0;
		st.rows = [...page.items, ...st.rows.filter((m) => !newer.has(keyOf(m)) && (m.internal_date < end || keyOf(m) === st.sel))].sort((a, b) => b.internal_date - a.internal_date);
		for (const key of st.picked) if (!st.rows.some((m) => keyOf(m) === key)) st.picked.delete(key);
	}
	renderList();
	if (!st.tier && !st.nat && !st.rows.length && st.label === "INBOX" && !st.synced.has(st.account)) await firstSync(gen);
}

async function firstSync(gen) {
	const account = st.account;
	st.synced.add(account);
	ui.rows.replaceChildren(spinner("Syncing your mailbox…"));
	try {
		await api(`/api/accounts/${account}/sync`, { method: "POST" });
		if (gen === st.gen) await loadList(true);
	} catch (e) {
		if (gen !== st.gen) return;
		st.error = `Sync failed: ${e.message}`;
		renderList();
	}
}

/** Proton and IMAP can't push: opening one of their folders asks for new mail (the server does it at most every 20 s). */
function poll() {
	if (st.tier || !["proton", "imap"].includes(accountById(st.account)?.provider)) return;
	api(`/api/accounts/${st.account}/sync`, { method: "POST" })
		.then((r) => (r?.changed || r?.deleted) && loadList(false))
		.catch(() => {});
}

async function loadMore() {
	if (st.q) return searchMore();
	if (st.loadingMore || !st.hasMore || !st.rows.length) return;
	st.loadingMore = true;
	const gen = st.gen;
	try {
		const page = await fetchPage(st.nat ? st.next : st.rows.at(-1).internal_date);
		if (gen !== st.gen) return;
		if (st.nat) st.next = page.next;
		const seen = new Set(st.rows.map(keyOf));
		st.rows.push(...page.items.filter((m) => !seen.has(keyOf(m))));
		st.hasMore = page.hasMore;
	} catch (e) {
		if (gen !== st.gen) return;
		Object.assign(st, { hasMore: false, error: e.message });
	} finally {
		st.loadingMore = false;
	}
	renderList();
}

/** After something changed on the server: the counts and page 1. */
export function refresh() {
	return Promise.all([loadViews().then(renderHead), loadList(false)]);
}

// ---------- drawing ----------

/** How far a sent message got: [icon, class of its colour, words]. */
export const DELIVERY = {
	sent: ["check", "muted", "Sent"],
	delivered: ["checks", "good", "Delivered"],
	deferred: ["clock", "slow", "Delayed, retrying"],
	bounced: ["alert", "error", "Bounced"],
	failed: ["alert", "error", "Failed"],
	rejected: ["alert", "error", "Rejected"],
	complained: ["spam", "error", "Marked as spam"],
};
export function tick(status) {
	const t = DELIVERY[status];
	return t ? h("span", { class: `tick ${t[1]}`, role: "img", "aria-label": t[2], title: t[2] }, icon(t[0])) : null;
}

/** A person's name over a message in a list; sent mail names who it went to. */
function whoOf(m) {
	const sent = !st.q && (st.tier === "SENT" || (!st.tier && st.label === "SENT"));
	if (sent && m.to_addr) {
		const names = everyone(m.to_addr).map(senderName);
		return { name: names[0], line: `To: ${names.join(", ")}` };
	}
	const name = senderName(m.from_addr) || "(no sender)";
	return { name, line: name };
}

function row(m) {
	const key = keyOf(m);
	const who = whoOf(m);
	const selecting = st.picked.size > 0;
	const picked = st.picked.has(key);
	const hit = st.ai?.hits?.get(key);
	const box = selecting ? h("span", { class: "box" }, picked ? icon("check") : null) : null;
	return h(
		"div",
		{ class: `row${m.unread ? " unread" : ""}`, "data-key": key, "aria-current": st.sel === key ? "true" : null },
		h("button", { type: "button", class: "pick", "aria-label": `Select the message from ${who.name}`, "aria-pressed": selecting ? String(picked) : null }, box, coco.avatar(who.name)),
		h(
			"button",
			{ type: "button", class: "row-main" },
			h(
				"span",
				{ class: "row-top" },
				m.unread ? h("span", { class: "unread-mark", role: "img", "aria-label": "Unread" }) : null,
				h("b", { class: "one-line", dir: "auto" }, who.line),
				timeElement(m.internal_date, st.q ? undefined : rowTime(m.internal_date)),
			),
			h(
				"span",
				{ class: "row-bottom" },
				h("span", { class: "subject-line one-line", dir: "auto" }, m.subject || "(no subject)"),
				tick(m.delivery),
				m.tier && m.tier !== st.tier ? h("span", { class: `pill tint-${tierTint(m.tier)}` }, tierName(m.tier)) : null,
			),
			// A search result also says why it was found, and in which mailbox.
			hit ? aiPreview(hit) : st.q ? h("span", { class: "snippet one-line", dir: "auto" }, m.snippet) : null,
			st.q && st.accounts.length > 1 ? h("span", { class: "row-meta small" }, m.account_email ?? accountById(m.account_id)?.email) : null,
		),
	);
}

const DRAFT_STATES = { queued: "Sending…", sending: "Sending…", waiting: "Waiting for a connection" };

/** Something being written. Opening it goes on with it. */
function draftRow(d) {
	const names = [d.to, d.cc, d.bcc].flatMap(everyone).map(senderName);
	const state = d.error ? "Not sent" : DRAFT_STATES[d.state];
	return h(
		"div",
		{ class: "row", "data-draft": d.id },
		h("span", { class: "pick" }, coco.avatar(names[0] ?? "?")),
		h(
			"button",
			{ type: "button", class: "row-main", onclick: () => compose(d) },
			h("span", { class: "row-top" }, h("b", { class: "one-line", dir: "auto" }, `To: ${names.join(", ") || "(no one yet)"}`), timeElement(d.updatedAt, rowTime(d.updatedAt))),
			h("span", { class: "row-bottom" }, h("span", { class: "subject-line one-line", dir: "auto" }, d.subject || d.text.replaceAll("\ufffc", " ").trim().slice(0, 120) || "(empty)"), state ? h("span", { class: `pill tint-${d.error ? 1 : 2}` }, state) : null),
		),
	);
}

const draftBlock = () => (draftsHere().length ? h("section", { class: "block" }, draftsHere().map(draftRow)) : null);

/** Rows in blocks, one for each day they came ("Today"); search results, which aren't in that order, in one. */
function blocks(rows) {
	const groups = [];
	for (const m of rows) {
		const name = st.q ? "" : dayGroup(m.internal_date);
		if (groups.at(-1)?.name !== name) groups.push({ name, rows: [] });
		groups.at(-1).rows.push(row(m));
	}
	return groups.map((g) => h("section", { class: "block" }, g.name ? h("h2", { class: "block-name" }, g.name) : null, g.rows));
}

const link = (label, onclick) => h("button", { type: "button", class: "link", onclick }, label);

/** Under the AI's results: what it says about them, and the way back to the ordinary ones. */
const aiBar = () =>
	h("div", { class: "ai-bar" }, icon("sparkle"), h("h1", { tabindex: "-1" }, "AI results"), link("Show normal results", showNormal), st.ai.note ? h("p", { dir: "auto" }, st.ai.note) : null);

/** Over the results of a search: how many there are. The AI's have their bar at the bottom. */
function searchTitle() {
	if (st.ai) return null;
	const n = st.rows.length;
	return h(
		"div",
		{ class: "list-title", role: "status" },
		h("h1", { dir: "auto" }, `${n}${st.hasMore ? "+" : ""} result${n === 1 ? "" : "s"}${st.q.typed ? ` for “${st.q.typed}”` : ""}`),
		st.pending ? h("span", { class: "spin", role: "img", "aria-label": "Searching your mailboxes" }) : null,
		link("Clear search", leaveSearch),
	);
}

export function renderHead() {
	if (st.picked.size) {
		ui.listHead.replaceChildren(
			h("div", { class: "list-title picking" }, iconButton("back", "End selection", { onclick: clearPicked }), h("h1", { role: "status" }, `${st.picked.size} selected`), h("button", { type: "button", class: "link", onclick: clearPicked }, "Cancel")),
		);
		return;
	}
	// The chips show from the moment the search field is used. They keep their place and the focus.
	const chips = ui.listHead.querySelector(".chips"), at = chips?.scrollLeft, focused = chips?.contains(document.activeElement) && document.activeElement.dataset.chip;
	const filters = st.q || document.activeElement === ui.q || focused || document.querySelector("dialog.picker") ? filterChips() : null;
	ui.listHead.replaceChildren(...[filters, st.q ? searchTitle() : folderTitle()].filter(Boolean));
	if (at && filters) filters.scrollLeft = at;
	if (focused) (filters.querySelector(`[data-chip="${focused}"]`) ?? filters.querySelector(`[data-chip="${focused.replace(/-x$/, "")}"]`))?.focus();
}

function folderTitle() {
	const t = listTitle();
	return (
		h("div", { class: "list-title" }, h("h1", {}, t.name), t.unread ? h("span", { class: "count" }, (st.tier || st.label) === "DRAFT" ? String(t.unread) : `${t.unread} unread`) : null, t.account ? h("p", { class: "muted small wrap" }, t.account) : null)
	);
}

const observer = new IntersectionObserver((entries) => entries.some((e) => e.isIntersecting) && loadMore(), { rootMargin: "400px" });
const EMPTY = { unread: "No unread mail.", STARRED: "No starred mail yet." };

function body() {
	if (!st.accounts.length) return [emptyState("No email account connected yet.", can("connect") ? h("div", { class: "actions" }, connectButtons(false)) : null)];
	if (st.ai?.state === "running") return [...(st.ai.hits.size ? blocks(st.rows) : [emptyState("What the AI finds appears here.")]), st.ai.node];
	if (st.ai?.state === "done") return [...(st.rows.length ? blocks(st.rows) : [emptyState("The AI found no message that matches.")]), aiBar()];
	if (st.ai?.state === "failed")
		return [h("div", { class: "ai-state", role: "alert" }, icon("alert"), h("p", {}, st.ai.message), aiButton("btn primary", "Try again"), link("Show normal results", showNormal))];
	if (st.rows.length || draftsHere().length) {
		return [
			aiOffered() ? aiButton("ai-row") : null,
			draftBlock(),
			...blocks(st.rows),
			st.error ? h("p", { class: "more error", role: "alert" }, st.error) : null,
			st.hasMore ? h("div", { class: "more" }, h("span", { class: "spin", role: "img", "aria-label": "Loading more" })) : null,
		];
	}
	if (st.error) return [emptyState("This didn't load.", h("p", { class: "error wrap", role: "alert" }, st.error), h("button", { type: "button", class: "btn", onclick: () => (st.q ? searchAgain() : loadList()) }, "Try again"))];
	if (st.loading || (st.q && st.pending)) return [spinner(st.q ? "Searching…" : "Loading…")];
	if (!st.q && st.tier === "inbox") return [allDone("Your inbox is empty.")];
	if (st.q) return [emptyState("Nothing found.", aiOffered() ? aiButton("btn primary") : null)];
	return [emptyState(EMPTY[st.tier] ?? "Nothing here.")];
}

export function renderList() {
	const focused = ui.rows.contains(document.activeElement) ? document.activeElement : null;
	const at = focused && [focused.closest("[data-key]")?.dataset.key, focused.className];
	renderHead();
	observer.disconnect();
	const parts = body().filter(Boolean);
	if (parts.length !== 1 || !parts[0].isConnected) ui.rows.replaceChildren(...parts); // the AI's steps stay as they are
	renderSelectionBar();
	if (at?.[0]) rowElement(at[0])?.querySelector(`.${at[1].split(" ")[0]}`)?.focus({ preventScroll: true });
	const more = ui.rows.querySelector(".more .spin");
	if (more) observer.observe(more);
}

/** Something being written changed. */
export const refreshDrafts = () => Promise.all([loadViews(), loadDrafts()]);

const rowElement = (key) => ui.rows.querySelector(`[data-key="${CSS.escape(key)}"]`);

/** Marks the open row without drawing the list again. */
export function markOpen(key) {
	ui.rows.querySelector("[aria-current]")?.removeAttribute("aria-current");
	if (key) rowElement(key)?.setAttribute("aria-current", "true");
}
export const focusRow = (key) => (rowElement(key) ?? ui.rows.querySelector(".row"))?.querySelector(".row-main")?.focus();

// ---------- selecting ----------

export function toggle(key) {
	if (!st.picked.delete(key)) st.picked.add(key);
	renderList();
}
export function clearPicked() {
	if (!st.picked.size) return;
	st.picked.clear();
	renderList();
}

const MOVES = {
	archive: { done: "Archived", change: { remove: ["INBOX"] } },
	trash: { done: "Moved to trash", change: { add: ["TRASH"], remove: ["INBOX"] } },
};

/** Runs `request` for every message, a few at a time; says how many failed. Resolves to the answers, or null when any failed. */
async function forEach(messages, request) {
	const failed = [], answers = [];
	const queue = [...messages];
	const worker = async () => {
		for (let m; (m = queue.shift()); ) {
			try {
				answers.push({ account: m.account_id, ...(await request(keyOf(m), m)) });
			} catch (e) {
				failed.push(e.message);
			}
			forgetMessage(keyOf(m));
		}
	};
	await Promise.all([worker(), worker(), worker(), worker()]);
	if (failed.length) coco.toast(`${failed.length} of ${messages.length} failed: ${failed[0]}`, { error: true });
	return failed.length ? null : answers;
}

/** Whether the view still shows a message after it was archived. */
const keepsArchived = () => st.tier === "all" || st.tier === "archive" || st.tier === "STARRED" || (!st.tier && st.label !== "INBOX");

/** Messages left this list: the open one closes, the rest is asked for again. */
function left(messages, stays) {
	if (stays) return;
	const keys = new Set(messages.map(keyOf));
	const at = st.rows.findIndex((m) => keys.has(keyOf(m)));
	st.rows = st.rows.filter((m) => !keys.has(keyOf(m)));
	if (!keys.has(st.sel)) return;
	renderList();
	closeMessage();
	const next = st.rows[Math.min(at, st.rows.length - 1)];
	if (next) focusRow(keyOf(next));
}

/** Archive or move to the trash. The server says how each message gets back to where it was, for Undo. */
export async function move(kind, messages) {
	const { done, change } = MOVES[kind];
	st.picked.clear();
	left(messages, kind === "archive" && keepsArchived());
	renderList();
	const answers = await forEach(messages, (key) => postMessage(key, "modify", change));
	await refresh();
	if (!answers) return;
	const words = messages.length > 1 ? `${done}: ${messages.length} messages` : done;
	const back = answers.filter((a) => a.undo).map((a) => ({ ...a.undo, account_id: a.account }));
	const undo = async () => {
		await forEach(back, (key, { add, remove }) => postMessage(key, "modify", { add, remove }));
		if (st.q) searchAgain();
		else await (st.nat ? loadList() : refresh());
	};
	coco.toast(words, back.length === messages.length ? { action: "Undo", run: undo } : {});
}

export async function setSeen(messages, seen) {
	for (const m of messages) m.unread = seen ? 0 : 1;
	st.picked.clear();
	renderList();
	await forEach(messages, (key) => postMessage(key, "seen", { seen }));
	await refresh();
}

export async function setStarred(messages, starred) {
	st.picked.clear();
	renderList();
	await forEach(messages, (key) => postMessage(key, "modify", starred ? { add: ["STARRED"] } : { remove: ["STARRED"] }));
	await refresh();
}

/** To another importance tier, or back to the tier of its address (null). */
export async function setTier(messages, tier) {
	st.picked.clear();
	left(messages, !st.tiers.some((t) => t.id === st.tier));
	renderList();
	const ok = await forEach(messages, (key) => postMessage(key, "tier", { tier }));
	// Search results aren't asked for again, so their pill is changed here.
	if (ok) for (const m of messages) m.tier = tier;
	await refresh();
	if (ok) coco.toast(tier ? `Moved to ${tierName(tier)}` : "Back to the address's own tier");
}

/** The entries of a "Move to…" menu. */
export const tierChoices = (run) => [
	...st.tiers.map((t) => h("button", { type: "button", class: "nav-item", onclick: () => run(t.id) }, h("span", { class: `dot tint-${tierTint(t.id)}`, "aria-hidden": "true" }), h("span", {}, t.name))),
	h("button", { type: "button", class: "nav-item", onclick: () => run(null) }, icon("restore"), h("span", {}, "Back to the address's tier")),
];

function renderSelectionBar() {
	ui.selbar.hidden = !st.picked.size;
	ui.tabs.hidden = st.picked.size > 0;
	if (!st.picked.size) return ui.selbar.replaceChildren();
	const chosen = () => st.rows.filter((m) => st.picked.has(keyOf(m)));
	const action = (name, label, run, cls) => h("button", { type: "button", class: cls, onclick: () => run(chosen()) }, icon(name), label);
	const anyUnread = chosen().some((m) => m.unread);
	const inTrash = !st.q && (st.tier === "TRASH" || (!st.tier && st.label === "TRASH" && !st.nat));
	const inStarred = st.tier === "STARRED" || (!st.tier && st.label === "STARRED");
	const more = h("details", { class: "menu up" });
	const fromMore = (fn) => (value) => {
		more.open = false;
		fn(chosen(), value);
	};
	more.append(
		h("summary", { "aria-label": "More actions" }, icon("more"), "More"),
		h(
			"div",
			{},
			h("button", { type: "button", class: "nav-item", onclick: () => fromMore(setStarred)(!inStarred) }, icon("star"), h("span", {}, inStarred ? "Unstar" : "Star")),
			tierChoices(fromMore(setTier)),
		),
	);
	const all = st.picked.size === st.rows.length;
	ui.selbar.replaceChildren(
		...[
			can("organize") && action("archive", "Archive", (m) => move("archive", m)),
			can("seen") && action(anyUnread ? "mail" : "unread", anyUnread ? "Mark as read" : "Mark as unread", (m) => setSeen(m, anyUnread)),
			can("organize") &&
				(inTrash
					? action("restore", "Restore", async (m) => {
							st.picked.clear();
							left(m, false);
							renderList();
							await forEach(m, (key) => postMessage(key, "modify", { add: ["INBOX"], remove: ["TRASH"] }));
							await refresh();
						})
					: action("trash", "Delete", (m) => move("trash", m), "danger")),
			action("checks", all ? "None" : "All", () => {
				if (all) return clearPicked();
				for (const m of st.rows) st.picked.add(keyOf(m));
				renderList();
			}),
			can("organize") && more,
		].filter(Boolean),
	);
}

// ---------- pointer and keyboard ----------

export function wireList() {
	const messageAt = (e) => {
		const el = e.target.closest("[data-key]");
		return el && st.rows.find((m) => keyOf(m) === el.dataset.key);
	};
	let held = null; // a long press that selected: the click that ends it does nothing more
	let timer;
	ui.rows.addEventListener("click", (e) => {
		const m = messageAt(e);
		if (!m) return;
		const key = keyOf(m);
		if (held === key) return (held = null);
		if (e.target.closest(".pick") || st.picked.size || e.ctrlKey || e.metaKey) toggle(key);
		else openMessage(m);
	});
	ui.rows.addEventListener("pointerdown", (e) => {
		const m = messageAt(e);
		held = null;
		if (!m) return;
		fetchMessage(keyOf(m)).catch(() => {}); // the press starts the download, before the click lands
		clearTimeout(timer);
		if (e.pointerType !== "mouse" && !st.picked.size) {
			timer = setTimeout(() => {
				held = keyOf(m);
				toggle(held);
			}, 500);
		}
	});
	for (const type of ["pointerup", "pointercancel", "pointerleave"]) ui.rows.addEventListener(type, () => clearTimeout(timer));
	ui.scroller.addEventListener("scroll", () => clearTimeout(timer), { passive: true });
	ui.rows.addEventListener("contextmenu", (e) => messageAt(e) && matchMedia("(pointer:coarse)").matches && e.preventDefault());
	// Up and down (or j and k) move between rows, x selects the one with the focus.
	ui.rows.addEventListener("keydown", (e) => {
		if (e.ctrlKey || e.metaKey || e.altKey) return;
		const current = e.target.closest("[data-key]");
		if (!current) return;
		const step = { ArrowDown: 1, j: 1, ArrowUp: -1, k: -1 }[e.key];
		if (step) {
			const rows = [...ui.rows.querySelectorAll("[data-key]")];
			rows[rows.indexOf(current) + step]?.querySelector(".row-main").focus();
		} else if (e.key === "x") toggle(current.dataset.key);
		else return;
		e.preventDefault();
	});
}
