// Search (docs/SHARED.md §3): the index tier while typing, paged by cursor; the upstream tier (every provider at once)
// on Enter. Results only append, never reorder; an item's data is the message row the list draws. The filters are in
// filters.js, Search with AI in agent.js.
import { dropAi, turnAi } from "./agent.js";
import { api } from "./api.js";
import { clearFilters, filtering, onFilters, TZ, wire } from "./filters.js";
import { loadList, renderHead, renderList } from "./list.js";
import { renderNav } from "./nav.js";
import { showBlank } from "./reader.js";
import { closeDrawer, goBack, showList, ui } from "./shell.js";
import { keyOf, st } from "./state.js";

const url = (q, tier, cursor) =>
	`/api/search?q=${encodeURIComponent(q.query)}&tier=${tier}&limit=30&tz=${encodeURIComponent(TZ)}${q.container ? `&container=${q.container}` : ""}${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`;
const append = (items) => {
	const seen = new Set(st.rows.map(keyOf));
	st.rows.push(...items.map((i) => i.data).filter((m) => !seen.has(keyOf(m))));
};

let timer;

/** The search is over: the field is empty again, the filters and any AI results are gone. The list it covered is the caller's to show. */
export function clearSearch() {
	clearTimeout(timer);
	ui.q.value = "";
	ui.top.classList.remove("searching");
	clearFilters();
	dropAi();
	if (st.q) st.gen++;
	Object.assign(st, { q: null, pending: 0, searchNext: null, error: "" });
}

/** Back to the list the search covered. */
export function leaveSearch() {
	if (!st.q) return clearSearch(), renderList();
	const before = st.before;
	clearSearch();
	Object.assign(st, before);
	renderNav();
	loadList(true);
}

/** full=false (while typing): the index tier only. full=true (Enter): also the upstream tier. */
function search(words, full = false) {
	const typed = words.trim();
	if (!typed && !filtering()) {
		if (st.q) leaveSearch();
		return;
	}
	const q = wire(typed);
	dropAi();
	if (!st.q) st.before = { tier: st.tier, account: st.account, label: st.label, nat: st.nat };
	const gen = ++st.gen;
	st.picked.clear();
	Object.assign(st, { q, tier: null, nat: null, rows: [], hasMore: false, searchNext: null, sel: null, error: "", loading: false, pending: full ? 2 : 1 });
	closeDrawer();
	goBack(() => {});
	showList();
	showBlank();
	renderNav();
	ui.scroller.scrollTop = 0;
	renderList();
	const done = () => {
		if (gen !== st.gen) return;
		st.pending--;
		renderList();
	};
	api(url(q, "index"))
		.then((r) => {
			if (gen !== st.gen) return;
			const rows = r.items.map((i) => i.data), mine = new Set(rows.map(keyOf)); // upstream hits may have come first: they stay below
			st.rows = [...rows, ...st.rows.filter((m) => !mine.has(keyOf(m)))];
			st.searchNext = r.next;
			st.hasMore = !!r.next;
		})
		.catch((e) => {
			if (gen === st.gen) st.error = e.message;
		})
		.finally(done);
	if (full)
		api(url(q, "upstream"))
			.then((r) => gen === st.gen && append(r.items))
			.catch(() => {}) // the index has answered
			.finally(done);
}

/** The search on screen once more: after it failed, or in place of what the AI found. */
export const searchAgain = () => search(st.q.typed, true);

/** Away from the AI's answer, back to the ordinary results. */
export function showNormal() {
	if (st.ai?.state === "done") searchAgain();
	else turnAi(null);
}

export async function searchMore() {
	if (st.loadingMore || !st.searchNext) return;
	st.loadingMore = true;
	const gen = st.gen;
	try {
		const r = await api(url(st.q, "index", st.searchNext));
		if (gen !== st.gen) return;
		append(r.items);
		st.searchNext = r.next;
		st.hasMore = !!r.next;
	} catch {
		st.hasMore = false;
	} finally {
		st.loadingMore = false;
	}
	renderList();
}

/** Wires the search field of the top bar. "/" and Ctrl+K go to it. */
export function initSearch() {
	ui.search.onsubmit = (e) => {
		e.preventDefault();
		clearTimeout(timer);
		search(ui.q.value, true);
		if (matchMedia("(max-width:719.9px)").matches) ui.q.blur();
	};
	onFilters(() => {
		clearTimeout(timer);
		if (!ui.q.value.trim() && !filtering()) leaveSearch();
		else search(ui.q.value, true);
	});
	ui.q.onfocus = () => renderHead();
	ui.q.oninput = () => {
		clearTimeout(timer);
		timer = setTimeout(() => search(ui.q.value), 300);
	};
	// On a phone the field stands in for the title only while it is used; the filters show just as long.
	ui.q.onblur = (e) => {
		if (ui.q.value || st.q || ui.listHead.contains(e.relatedTarget) || document.querySelector("dialog[open]")) return;
		ui.top.classList.remove("searching");
		renderHead();
	};
	// The field's own X and Escape empty it.
	ui.q.addEventListener("search", () => ui.q.value || search(""));
	ui.q.onkeydown = (e) => {
		if (e.key !== "Escape") return;
		e.preventDefault();
		e.stopPropagation(); // Escape here empties the field; it doesn't also close the open message
		clearTimeout(timer);
		leaveSearch();
		ui.q.blur();
	};
	document.addEventListener("keydown", (e) => {
		if (document.querySelector("dialog[open]") || e.target.closest?.("input, textarea, select")) return;
		if (e.key === "/" || (e.key === "k" && (e.ctrlKey || e.metaKey))) {
			e.preventDefault();
			ui.top.classList.add("searching");
			ui.q.focus();
		}
	});
}
