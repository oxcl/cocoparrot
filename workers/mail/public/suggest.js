// The people suggested while an address is typed, in a list floating under the field.
import { api } from "./api.js";

const { h } = coco;
const HOUR = 3600_000;
let people = [], at = 0;

/** Asked for when someone starts to write; searched here from then on. */
export function loadPeople() {
	if (Date.now() - at < HOUR) return;
	at = Date.now();
	api("/api/contacts").then((r) => (people = r.items), () => (at = 0));
}

/** Where the address being typed begins: after the last comma that isn't inside a quoted name. */
const lastStart = (text) => {
	let quoted = false, start = 0;
	[...text].reduce((i, ch) => {
		if (ch === '"') quoted = !quoted;
		else if (!quoted && (ch === "," || ch === ";")) start = i + ch.length;
		return i + ch.length;
	}, 0);
	return start;
};
const fold = (s) => s.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();
const written = (p) => (!p.name ? p.address : `${/[()<>@,;:\\".[\]]/.test(p.name) ? `"${p.name.replace(/(["\\])/g, "\\$1")}"` : p.name} <${p.address}>`);

/** Everyone with a word or an address that begins like this, the likeliest first. */
export function matches(typed, others = "", limit = 6) {
	const wanted = fold(typed.trim());
	if (!wanted) return [];
	const taken = others.toLowerCase();
	return people.filter((p) => !taken.includes(p.address) && (p.address.startsWith(wanted) || p.address.split("@")[1].startsWith(wanted) || ` ${fold(p.name)}`.includes(` ${wanted}`))).slice(0, limit);
}

let ids = 0;
/** Makes `input` suggest people. Resolves nothing by itself: what is typed always counts as typed. */
export function suggestPeople(input) {
	const id = `people-${++ids}`;
	const list = h("div", { class: "suggest", role: "listbox", id, hidden: true });
	let shown = [], on = 0;
	const attrs = { role: "combobox", "aria-autocomplete": "list", "aria-controls": id, "aria-expanded": "false" };
	for (const k in attrs) input.setAttribute(k, attrs[k]);
	const draw = () => {
		list.hidden = !shown.length;
		input.setAttribute("aria-expanded", String(!!shown.length));
		list.replaceChildren(
			...shown.map((p, i) =>
				h(
					"div",
					{ role: "option", id: `${id}-${i}`, "aria-selected": String(i === on), onpointerdown: (e) => { e.preventDefault(); take(p); } },
					h("b", { class: "wrap", dir: "auto" }, p.name || p.address),
					p.name ? h("span", { class: "muted small wrap" }, p.address) : null,
				),
			),
		);
		if (shown.length) input.setAttribute("aria-activedescendant", `${id}-${on}`);
		else input.removeAttribute("aria-activedescendant");
	};
	const show = (next) => {
		shown = next;
		on = 0;
		draw();
	};
	const take = (p) => {
		const start = lastStart(input.value);
		input.value = `${input.value.slice(0, start).trimEnd()}${start ? " " : ""}${written(p)}, `;
		show([]);
		input.dispatchEvent(new Event("input", { bubbles: true }));
		input.scrollLeft = input.scrollWidth;
	};
	input.addEventListener("input", () => {
		const start = lastStart(input.value);
		show(matches(input.value.slice(start), input.value.slice(0, start)));
	});
	input.addEventListener("blur", () => show([]));
	input.addEventListener("keydown", (e) => {
		if (!shown.length) return;
		const step = { ArrowDown: 1, ArrowUp: -1 }[e.key];
		if (step) {
			on = (on + step + shown.length) % shown.length;
			draw();
		} else if ((e.key === "Enter" && !e.ctrlKey && !e.metaKey) || e.key === "Tab") take(shown[on]);
		else if (e.key === "Escape") show([]);
		else return;
		e.preventDefault();
		e.stopPropagation();
	});
	return list;
}
