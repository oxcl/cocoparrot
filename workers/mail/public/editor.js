// The text of a message, with its formatting and images. The page edits HTML; what is kept is the plain text and the marks
// on it (docs/mail/API.md §5), so nothing pasted or dropped can bring anything else along.
const { h, icon } = coco;
const IMAGE = "\ufffc";
const WIDEST = 1600; // an image in the text; as a file it goes as it is
const TAGS = { bold: "b", italic: "i", underline: "u", strike: "s", large: "font", link: "a" };
const TYPES = { B: "bold", STRONG: "bold", I: "italic", EM: "italic", U: "underline", S: "strike", STRIKE: "strike", DEL: "strike" };
const BLOCKS = new Set(["DIV", "P", "LI", "UL", "OL", "BLOCKQUOTE", "H1", "H2", "H3", "PRE"]);

/** What a person typed as a link: an address of the web, of mail, or nothing usable. */
export function linkOf(typed) {
	const s = typed.trim();
	if (!s || /\s/.test(s)) return null;
	if (/^(https?:\/\/|mailto:|tel:)./i.test(s)) return s;
	if (/^[^@/:]+@[^@/:]+\.[^@/:]+$/.test(s)) return `mailto:${s}`;
	return /^[^/:]+\.[^/:.]+(:\d+)?([/?#].*)?$/.test(s) ? `https://${s}` : null;
}

function markOf(el) {
	if (el.tagName === "A") {
		const href = linkOf(el.getAttribute("href") ?? "");
		return href ? { type: "link", href } : null;
	}
	if (el.tagName === "FONT") return Number(el.getAttribute("size")) > 3 ? { type: "large" } : null;
	return TYPES[el.tagName] ? { type: TYPES[el.tagName] } : null;
}

/** The text in `root` and its marks: every block is a line. */
export function readText(root) {
	let text = "", begun = false, pending = false;
	const marks = [];
	const line = () => {
		if (pending) text += "\n";
		pending = false;
		begun = true;
	};
	const put = (s, on) => {
		line();
		const start = text.length;
		text += s;
		for (const m of on) {
			const before = marks.findLast((x) => x.type === m.type && x.href === m.href);
			if (before?.end === start && m.type !== "image") before.end = text.length;
			else marks.push({ type: m.type, start, end: text.length, ...(m.href ? { href: m.href } : {}), ...(m.file ? { file: m.file, width: m.width } : {}) });
		}
	};
	const walk = (node, on) => {
		for (const child of node.childNodes) {
			if (child.nodeType === 3) child.data && put(child.data.replaceAll("\u00a0", " ").replaceAll(IMAGE, ""), on);
			else if (child.nodeType !== 1) continue;
			else if (child.tagName === "BR") {
				line();
				if (child.nextSibling) text += "\n"; // the last one only holds the line open
			} else if (child.tagName === "IMG") {
				if (child.dataset.file) put(IMAGE, [...on, { type: "image", file: child.dataset.file, width: Number(child.dataset.width) || 600 }]);
			} else if (BLOCKS.has(child.tagName)) {
				if (begun) pending = true;
				walk(child, on);
				begun = pending = true;
			} else {
				const mark = markOf(child);
				walk(child, mark && !on.some((m) => m.type === mark.type) ? [...on, mark] : on);
			}
		}
	};
	walk(root, []);
	return { text, marks: marks.sort((a, b) => a.start - b.start || b.end - a.end) };
}

/** The nodes for a text and its marks. `src(file)`: where an image is. */
export function showText(text, marks, src) {
	let from = 0;
	return text.split("\n").map((words) => {
		const start = from, end = (from += words.length + 1) - 1;
		const here = marks.filter((m) => m.start < end && m.end > start);
		const cuts = [...new Set([start, end, ...here.flatMap((m) => [m.start, m.end]).filter((x) => x > start && x < end)])].sort((a, b) => a - b);
		const parts = cuts.slice(0, -1).map((a, i) => {
			const on = here.filter((m) => m.start <= a && m.end >= cuts[i + 1]);
			const image = on.find((m) => m.type === "image");
			return on.reduce(
				(inner, m) => (TAGS[m.type] ? h(TAGS[m.type], m.type === "link" ? { href: m.href } : m.type === "large" ? { size: "5" } : {}, inner) : inner),
				image ? imageNode(image, src(image.file)) : document.createTextNode(text.slice(a, cuts[i + 1])),
			);
		});
		return h("div", { dir: "auto" }, parts.length ? parts : h("br"));
	});
}
const imageNode = ({ file, width }, src) => h("img", { src, alt: "", "data-file": file, "data-width": String(width) });

const asUrl = (blob) =>
	new Promise((done, failed) => {
		const r = new FileReader();
		r.onload = () => done(r.result);
		r.onerror = () => failed(r.error);
		r.readAsDataURL(blob);
	});

/** A picture no wider or higher than mail needs; null for what is no picture the browser knows. */
async function fitted(blob) {
	const bitmap = await createImageBitmap(blob).catch(() => null);
	if (!bitmap) return null;
	const scale = Math.min(1, WIDEST / Math.max(bitmap.width, bitmap.height));
	if (scale === 1) return { blob, width: bitmap.width };
	const canvas = h("canvas", { width: Math.round(bitmap.width * scale), height: Math.round(bitmap.height * scale) });
	canvas.getContext("2d").drawImage(bitmap, 0, 0, canvas.width, canvas.height);
	const type = blob.type === "image/png" ? "image/png" : "image/jpeg";
	return { blob: await new Promise((done) => canvas.toBlob(done, type, 0.85)), width: canvas.width };
}

/**
 * Where a message is written, and the bar of what can be done with it.
 * `src(file)`: where an image of the draft is; `addImage(blob, name)`: makes a file of the draft of it, its id;
 * `addFiles(files)`: attaches what is no picture.
 */
export function editor({ text, marks, src, addImage, addFiles }) {
	const box = h("div", { class: "input writing", contenteditable: "true", role: "textbox", "aria-multiline": "true", "aria-label": "Message", "data-placeholder": "Write your message", dir: "auto" });
	if (text) box.replaceChildren(...showText(text, marks ?? [], src));
	const changed = () => box.dispatchEvent(new Event("input", { bubbles: true }));
	const run = (command, value) => {
		box.focus();
		document.execCommand(command, false, value);
		showState();
	};
	const empty = () => box.classList.toggle("empty", !box.textContent && !box.querySelector("img") && box.children.length < 2);
	box.addEventListener("input", empty);
	empty();

	/** Where the cursor was, for when a dialog or the file picker had the focus meanwhile. */
	let place = null;
	const keepPlace = () => {
		const s = getSelection();
		if (s.rangeCount && box.contains(s.anchorNode)) place = s.getRangeAt(0).cloneRange();
	};
	const back = () => {
		box.focus();
		if (!place) return;
		getSelection().removeAllRanges();
		getSelection().addRange(place);
	};

	async function pictures(files) {
		keepPlace();
		const others = [];
		for (const f of files) {
			const image = /^image\//.test(f.type) ? await fitted(f) : null;
			if (!image) {
				others.push(f);
				continue;
			}
			const file = addImage(image.blob, f.name || "image.png");
			const url = await asUrl(image.blob);
			back();
			document.execCommand("insertHTML", false, imageNode({ file, width: image.width }, url).outerHTML);
			keepPlace();
		}
		if (others.length) addFiles(others);
		changed();
	}

	async function link() {
		keepPlace();
		const s = getSelection(), at = (s.anchorNode?.nodeType === 3 ? s.anchorNode.parentElement : s.anchorNode)?.closest?.("a");
		const old = at && box.contains(at) ? at : null;
		const words = old ? old.textContent : place && !place.collapsed ? place.toString() : "";
		const address = h("input", { class: "input", inputmode: "url", autocapitalize: "none", spellcheck: "false", "aria-label": "Address", placeholder: "example.com", value: old?.getAttribute("href") ?? "" });
		const shown = h("input", { class: "input", "aria-label": "Text", placeholder: "Text (optional)", value: words });
		const wrong = h("p", { class: "error", role: "alert", hidden: true }, "That is no address.");
		const picksText = !!words && !old;
		const finish = (f) => {
			dialog.close();
			back();
			if (old) {
				const r = document.createRange();
				r.selectNodeContents(old);
				getSelection().removeAllRanges();
				getSelection().addRange(r);
			}
			f();
			changed();
			showState();
		};
		const form = h("form", { class: "stack", onsubmit: (e) => {
			e.preventDefault();
			e.stopPropagation();
			const href = linkOf(address.value);
			if (!href) return void (wrong.hidden = false);
			finish(() => {
				const label = shown.value.trim() || address.value.trim();
				if ((picksText || old) && label === words) document.execCommand("createLink", false, href);
				else document.execCommand("insertHTML", false, h("a", { href }, label).outerHTML);
			});
		} }, address, shown, wrong, h("div", { class: "actions" }, h("button", { class: "btn primary" }, "Save"), old ? h("button", { type: "button", class: "btn", onclick: () => finish(() => document.execCommand("unlink")) }, "Remove link") : null));
		const dialog = coco.modal({ title: old ? "Link" : "Add a link", body: form });
		address.focus();
	}

	/** Makes the selected lines a list, or plain lines again when they are one. */
	function list(numbered) {
		back();
		const { text: all, marks: on } = readText(box);
		const [from, to] = [offset(place?.startContainer, place?.startOffset), offset(place?.endContainer, place?.endOffset)];
		const next = listed(all, on, from, to, numbered);
		// Written over the old lines as one step, so that the browser's own undo takes it back.
		const r = document.createRange();
		r.selectNodeContents(box);
		getSelection().removeAllRanges();
		getSelection().addRange(r);
		const holder = h("div", {}, showText(next.text, next.marks, (id) => box.querySelector(`img[data-file="${CSS.escape(id)}"]`)?.src ?? src(id)));
		document.execCommand("insertHTML", false, holder.innerHTML);
		put(next.end);
		changed();
	}
	/** How far into the text a place of the page is. */
	function offset(node, at) {
		if (!node) return readText(box).text.length;
		const r = document.createRange();
		r.setStart(box, 0);
		r.setEnd(node, at);
		const before = h("div", {}, r.cloneContents());
		// An empty line that was cut open has nothing to hold it.
		const last = before.lastElementChild;
		if (last && BLOCKS.has(last.tagName) && !last.childNodes.length) last.append(h("br"));
		return readText(before).text.length;
	}
	/** Puts the cursor that far into the text. */
	function put(at) {
		let from = 0;
		for (const line of box.children) {
			const { length } = readText(line).text;
			if (at <= from + length) {
				const walk = document.createTreeWalker(line, NodeFilter.SHOW_TEXT);
				let left = at - from;
				for (let n = walk.nextNode(); n; n = walk.nextNode()) {
					if (left <= n.length) return getSelection().collapse(n, left);
					left -= n.length;
				}
				return getSelection().collapse(line, line.childNodes.length);
			}
			from += length + 1;
		}
	}

	box.addEventListener("keydown", (e) => {
		const key = e.key.toLowerCase();
		if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && key === "k") {
			e.preventDefault();
			return link();
		}
		if (e.key !== "Enter" || e.shiftKey || e.ctrlKey || e.metaKey || e.isComposing || !getSelection().isCollapsed) return;
		// Enter goes on with a list, and ends it on an empty item.
		keepPlace();
		const at = offset(place?.startContainer, place?.startOffset), { text: all } = readText(box);
		const start = all.lastIndexOf("\n", at - 1) + 1, item = /^(?:• |(\d{1,3})\. )/.exec(all.slice(start, at));
		if (!item) return;
		e.preventDefault();
		if (all.slice(start).split("\n")[0] === item[0]) {
			for (let i = 0; i < item[0].length; i++) document.execCommand("delete");
		} else {
			document.execCommand("insertParagraph");
			document.execCommand("insertText", false, item[1] ? `${Number(item[1]) + 1}. ` : "• ");
		}
	});
	box.addEventListener("paste", (e) => {
		e.preventDefault();
		const files = [...e.clipboardData.files], words = e.clipboardData.getData("text/plain");
		if (words) document.execCommand("insertText", false, words.replaceAll("\r\n", "\n"));
		else if (files.length) pictures(files);
	});

	const pick = h("input", { type: "file", accept: "image/*", multiple: true, hidden: true, onchange: () => { const files = [...pick.files]; pick.value = ""; back(); pictures(files); } });
	// The text keeps the focus, and with it the phone its keyboard.
	const tool = (name, content, run, state) => {
		const b = h("button", { type: "button", class: "icon-btn", "aria-label": name, title: name, onclick: run, onmousedown: (e) => e.preventDefault() }, content);
		if (state) b.dataset.state = state;
		return b;
	};
	const tools = [
		tool("Add an image", icon("image"), () => { keepPlace(); pick.click(); }),
		tool("Link", icon("link"), link),
		tool("Bold", h("b", {}, "B"), () => run("bold"), "bold"),
		tool("Italic", h("i", {}, "I"), () => run("italic"), "italic"),
		tool("Underline", h("u", {}, "U"), () => run("underline"), "underline"),
		tool("Strikethrough", h("s", {}, "S"), () => run("strikeThrough"), "strikeThrough"),
		tool("Large text", "Aa", () => run("fontSize", large() ? "3" : "5"), "large"),
		tool("Bulleted list", icon("list"), () => { keepPlace(); list(false); }),
		tool("Numbered list", icon("numbers"), () => { keepPlace(); list(true); }),
		pick,
	];
	const large = () => Number(document.queryCommandValue?.("fontSize")) > 3;
	const showState = () => {
		if (!box.contains(getSelection().anchorNode)) return;
		for (const b of tools) if (b.dataset.state) b.setAttribute("aria-pressed", String(b.dataset.state === "large" ? large() : !!document.queryCommandState?.(b.dataset.state)));
	};
	const watch = () => (box.isConnected ? showState() : document.removeEventListener("selectionchange", watch));
	document.addEventListener("selectionchange", watch);

	return { box, tools, pictures, read: () => readText(box), toStart: () => { box.focus(); getSelection().collapse(box, 0); } };
}

/** The lines from `from` to `to` as list items, or no longer so when all of them are. */
export function listed(text, marks, from, to, numbered) {
	const item = /^(• |\d{1,3}\. )/, mine = numbered ? /^\d{1,3}\. / : /^• /;
	const first = text.lastIndexOf("\n", from - 1) + 1, after = text.indexOf("\n", to), last = after < 0 ? text.length : after;
	const lines = text.slice(first, last).split("\n"), off = lines.every((l) => mine.test(l));
	const edits = []; // what each line begins with now, and what it will
	let at = first;
	lines.forEach((l, i) => {
		edits.push({ at, cut: item.exec(l)?.[0].length ?? 0, put: off ? "" : numbered ? `${i + 1}. ` : "• " });
		at += l.length + 1;
	});
	/** Where a place in the old text is in the new one. */
	const moved = (p, isStart) => edits.reduce((n, e) => (p < e.at || (p === e.at && !isStart) ? n : n + e.put.length - Math.min(e.cut, p - e.at)), p);
	const next = edits.reduceRight((s, e) => s.slice(0, e.at) + e.put + s.slice(e.at + e.cut), text);
	return { text: next, marks: marks.map((m) => ({ ...m, start: moved(m.start, true), end: moved(m.end, false) })).filter((m) => m.end > m.start), end: moved(to, true) };
}
