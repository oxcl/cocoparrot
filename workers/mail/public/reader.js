// The reading pane: the message that was opened, in its conversation. The bars act on that message; every other one of the
// conversation unfolds where it stands and has its own answer buttons.
import { DocumentTranslation, TranslateClient, TranslationPrefs, translateBar, translatingPill } from "/translate/translate.js";
import { api, attempt, fetchMessage, forgetMessage, messagePath, postMessage } from "./api.js";
import { compose } from "./compose.js";
import { fullDate, timeElement } from "./dates.js";
import { inviteCard } from "./invite.js";
import { DELIVERY, focusRow, markOpen, move, refresh, renderList, setSeen, setStarred, setTier, tick, tierChoices } from "./list.js";
import { loadViews } from "./nav.js";
import { everyone, senderEmail, senderName } from "./people.js";
import { openSettings } from "./settings.js";
import { emptyState, errorLine, goBack, iconButton, showDetail, showList, spinner, ui } from "./shell.js";
import { can, keyOf, st, tierName, tierTint } from "./state.js";

const { h, icon } = coco;

export const trPrefs = new TranslationPrefs();
const trClient = new TranslateClient((json) => api("/api/translate/document", { method: "POST", json }));

/** The reading pane with nothing in it. */
export function showBlank() {
	conversation = null;
	ui.detail.replaceChildren(emptyState("Select a message to read it."));
}

/** Closes the open message: on a phone back to the list, and the focus back to its row. */
export function closeMessage() {
	const key = st.sel;
	st.sel = null;
	goBack(() => {});
	showList();
	showBlank();
	markOpen(null);
	if (key) focusRow(key);
}

const back = () => iconButton("back", "Back to the list", { class: "icon-btn phone-only", "data-close": true, onclick: closeMessage });

export async function openMessage(row) {
	const key = keyOf(row);
	st.sel = key;
	markOpen(key);
	showDetail();
	conversation = null;
	ui.detail.replaceChildren(h("div", { class: "tools" }, back()), spinner()); // never leave the previous message on screen
	const others = api(`${messagePath(key)}/thread`).catch(() => null); // without it the message is still there to read
	let m;
	try {
		m = await fetchMessage(key);
	} catch (e) {
		if (st.sel !== key) return;
		ui.detail.replaceChildren(
			h("div", { class: "tools" }, back()),
			emptyState("Couldn't load this message.", errorLine(e.message), h("button", { type: "button", class: "btn", onclick: () => openMessage(row) }, "Try again")),
		);
		return;
	}
	if (st.sel !== key) return; // something else was opened meanwhile, or the settings
	draw(row, key, m);
	if (matchMedia("(max-width:719.9px)").matches) ui.detail.querySelector("[data-close]").focus();
	markRead(row, key, m);
	const thread = await others;
	if (thread && st.sel === key) placeOthers(thread.items);
}

function markRead(row, key, m) {
	if (!m.labels.includes("UNREAD") || !can("seen")) return;
	m.labels = m.labels.filter((l) => l !== "UNREAD");
	for (const r of [row, st.rows.find((x) => keyOf(x) === key)]) if (r) r.unread = 0;
	renderList();
	postMessage(key, "seen", { seen: true }).then(loadViews).then(renderList).catch(() => {});
}

// ---------- the conversation ----------

let conversation = null; // { key, account, scroller, main, others: Map of the other messages' elements by key }

/** The other messages, folded, before and after the one that was opened, which stays where it is on screen. */
function placeOthers(items) {
	const c = conversation;
	const at = items.findIndex((r) => (r.account_id ??= c.account) && keyOf(r) === c.key);
	if (at < 0) return;
	const top = c.main.getBoundingClientRect().top;
	const keys = new Set(items.map(keyOf));
	for (const [key, el] of c.others) if (!keys.has(key)) el.remove(), c.others.delete(key);
	const element = (r) => {
		const key = keyOf(r);
		if (key === c.key) return c.main;
		if (!c.others.has(key)) c.others.set(key, folded(r, key));
		return c.others.get(key);
	};
	// Only what is out of place moves: a mail's frame that is taken out and put back loads again.
	items.map(element).forEach((el, i) => {
		if (c.scroller.children[i] !== el) c.scroller.insertBefore(el, c.scroller.children[i] ?? null);
	});
	c.scroller.scrollTop += c.main.getBoundingClientRect().top - top;
}

/** What came in or went meanwhile. `accounts`: only when it is of one of these. */
export async function refreshConversation(accounts) {
	const c = conversation;
	if (!c || (accounts && !accounts.has(c.account))) return;
	const thread = await api(`${messagePath(c.key)}/thread`).catch(() => null);
	if (thread && conversation === c) placeOthers(thread.items);
}

/** Another message of the conversation: a line that opens it in its place, and closes it again. */
function folded(row, key) {
	const name = senderName(row.from_addr) || "(no sender)";
	const box = h("article", { class: "message" });
	const line = h(
		"button",
		{ type: "button", class: "fold", "aria-expanded": "false" },
		coco.avatar(name),
		h(
			"span",
			{ class: "grow wrap" },
			h("span", { class: "row-top" }, row.unread ? h("span", { class: "unread-mark", role: "img", "aria-label": "Unread" }) : null, h("b", { class: "wrap", dir: "auto" }, name), timeElement(row.internal_date)),
			h("span", { class: "snippet wrap", dir: "auto" }, row.snippet),
		),
	);
	let shown = null;
	line.onclick = async () => {
		if (shown) {
			shown.remove();
			shown = null;
			return line.setAttribute("aria-expanded", "false");
		}
		line.setAttribute("aria-expanded", "true");
		const mine = (shown = h("div", {}, spinner()));
		box.append(mine);
		try {
			const m = await fetchMessage(key);
			if (shown !== mine) return;
			mine.replaceChildren(...message(row, key, m), can("send") ? h("div", { class: "replybar" }, answers(row, key, m)) : "");
			line.querySelector(".unread-mark")?.remove();
			markRead(row, key, m);
		} catch (e) {
			mine.replaceChildren(errorLine(e.message));
		}
	};
	box.append(line);
	return box;
}

/**
 * Mail is written for a white page. It gets the panel's colour instead, and in dark mode it is turned to light on dark:
 * inverted, with its images turned back, as in the Android app. A mail that brings its own background keeps it.
 */
const LOOK = () =>
	matchMedia("(prefers-color-scheme:dark)").matches
		? "html{background:#e3e2e0;color:#1d1a13;filter:invert(1) hue-rotate(180deg)}img,picture,video{filter:invert(1) hue-rotate(180deg)}"
		: "html{background:#faf8f3;color:#26241f}";

/**
 * A mail's body, the original or its translation: HTML in the sandboxed frame, plain text as text.
 * Defence in depth on top of server-side sanitizing: no scripts (the sandbox and both policies), only our own image copies,
 * inline CSS only. allow-same-origin is there for this page to measure the mail, so that a conversation scrolls as one; with
 * no script allowed in the frame the mail itself can do nothing with it, so never add allow-scripts. allow-popups lets links
 * open in a NEW tab that cannot reach the app (noopener).
 */
function mailBody({ html, text }) {
	if (!html) return h("pre", { class: "mail-text", dir: "auto" }, text ?? "");
	const frame = h("iframe", { class: "mail-frame", title: "Message", referrerpolicy: "no-referrer", sandbox: "allow-same-origin allow-popups allow-popups-to-escape-sandbox" });
	frame.srcdoc = `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src ${location.origin} data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'"><meta name="viewport" content="width=device-width,initial-scale=1"><style>${LOOK()}html{-webkit-text-size-adjust:100%}html,body{height:auto!important;min-height:0!important}body{margin:12px;overflow-wrap:anywhere;font-family:system-ui,sans-serif}img{max-width:100%;height:auto}</style>${html}`;
	frame.onload = () => fit(frame);
	return frame;
}

/** As high as the mail in it. A mail sized by the window's height would grow with every fit, so there is an end to them. */
function fit(frame) {
	const page = frame.contentDocument?.documentElement;
	if (!page) return;
	let left = 40, was = 0;
	const measure = () => {
		const height = Math.ceil(page.getBoundingClientRect().height) + (page.scrollWidth > page.clientWidth ? 18 : 0); // room for a scroll bar
		if (!height || height === was || !left--) return;
		frame.style.height = `${(was = height)}px`;
	};
	measure();
	new ResizeObserver(measure).observe(page);
}

/** The words of an HTML mail, for quoting. The document it is read in is never shown and runs nothing. */
function plainText(html) {
	const doc = new DOMParser().parseFromString(html, "text/html");
	for (const e of doc.querySelectorAll("style, script, title")) e.remove();
	for (const e of doc.querySelectorAll("br, p, div, tr, li, h1, h2, h3, h4")) e.after("\n");
	for (const e of doc.querySelectorAll("td, th")) e.after(" ");
	return doc.body.textContent.replace(/[ \t]+/g, " ").replace(/\s*\n\s*\n\s*/g, "\n\n").trim();
}

/** The body with the translate bar over it; original and translation both stay loaded, so switching is instant. */
function translated(m, subject) {
	const sender = senderEmail(m.from);
	const t = new DocumentTranslation({ client: trClient, prefs: trPrefs, contact: sender ? `mail:${sender}` : null });
	const original = mailBody(m);
	const box = h("div", { class: "body" }, translateBar(t, { what: "mail", contact: senderName(m.from) || "this sender", onSettings: () => openSettings("translation") }), translatingPill(t), original);
	let drawn = null, copy = null; // the answer that `copy` shows
	t.subscribe(() => {
		if (t.answer && t.answer !== drawn) {
			copy?.remove();
			original.after((copy = mailBody((drawn = t.answer))));
		}
		original.hidden = !!t.answer;
		if (copy) copy.hidden = !t.answer;
		subject.textContent = t.answer?.subject || m.subject || "(no subject)";
	});
	t.open(m);
	return box;
}

const fileSize = (n) => (n >= 1024 * 1024 ? `${(n / 1024 / 1024).toFixed(1)} MB` : `${Math.max(1, Math.round(n / 1024))} KB`);

/** "to a, b and 5 more", opening to all of them when it is long. */
function recipients(m) {
	const all = [`to ${m.to || "undisclosed recipients"}`, m.cc && `cc ${m.cc}`].filter(Boolean).join(", ");
	if (all.length <= 120) return h("div", { class: "muted small wrap", dir: "auto" }, all);
	const first = everyone(m.to || m.cc)[0];
	return h("details", { class: "muted small wrap" }, h("summary", {}, `to ${first} and others`), h("div", { dir: "auto" }, all));
}

function deliveryDetails(m) {
	const box = h(
		"div",
		{ class: "notes stacked", hidden: true },
		m.delivery.recipients.map((r) =>
			h(
				"div",
				{ class: "wrap" },
				tick(r.status),
				" ",
				h("b", {}, r.to),
				`: ${DELIVERY[r.status]?.[2] ?? r.status}, ${fullDate(new Date(r.ts).getTime())}`,
				r.detail ? h("div", { class: "muted small" }, r.detail) : null,
			),
		),
		h("div", { class: "muted small" }, "Read receipts aren't available (no open tracking)."),
	);
	const button = h(
		"button",
		{
			type: "button",
			class: "delivery",
			title: "Delivery details",
			"aria-expanded": "false",
			onclick: () => {
				box.hidden = !box.hidden;
				button.setAttribute("aria-expanded", String(!box.hidden));
			},
		},
		tick(m.delivery.status),
		DELIVERY[m.delivery.status]?.[2] ?? m.delivery.status,
	);
	return [button, box];
}

/** The address a domain mail arrived at, and the mailing list's way out. */
function listStrip(row, key, m) {
	if (!m.alias && !m.unsubscribe) return null;
	const account = Number(key.split("/")[0]);
	const toggleAlias = async () => {
		const enabled = !m.alias.enabled;
		if (!enabled && !(await coco.confirm(`Disable ${m.alias.address}? Senders will get a rejection and nothing more arrives from it.`, "Disable"))) return;
		await attempt(async () => {
			await api(`/api/accounts/${account}/aliases/${encodeURIComponent(m.alias.address)}`, { method: "PATCH", json: { enabled } });
			forgetMessage(key);
			await openMessage(st.rows.find((r) => keyOf(r) === st.sel) ?? row);
		});
	};
	const unsubscribe = async (e) => {
		const button = e.currentTarget;
		const title = m.alias ? `Unsubscribe and disable ${m.alias.address}?` : "Unsubscribe from this sender?";
		if (!(await coco.dialog({ title, body: [], action: "Unsubscribe" }))) return;
		button.disabled = true;
		await attempt(async () => {
			const r = await postMessage(key, "unsubscribe", {});
			if (r.method === "manual") {
				// Opening a tab after a wait is often blocked, so the page is one more click away.
				const go = /^https?:/i.test(r.url) && (await coco.dialog({ title: "One more step", body: [h("p", {}, "This sender wants you to unsubscribe on its own page.")], action: "Open the page" }));
				if (go) window.open(r.url, "_blank", "noopener");
				return;
			}
			forgetMessage(key);
			coco.toast(r.disabledAlias ? `Unsubscribed. ${r.disabledAlias} is now disabled.` : "Unsubscribed.");
			await openMessage(st.rows.find((r) => keyOf(r) === st.sel) ?? row);
		});
		button.disabled = false;
	};
	return h(
		"div",
		{ class: "notes" },
		m.alias
			? h("span", { class: "wrap" }, "Received at ", h("b", {}, m.alias.address), `, ${m.alias.count} mail${m.alias.count === 1 ? "" : "s"}`)
			: h("span", {}, "This is a mailing list."),
		h(
			"span",
			{ class: "actions" },
			m.alias && can("organize") ? h("button", { type: "button", class: m.alias.enabled ? "link danger" : "link", onclick: toggleAlias }, m.alias.enabled ? "Disable this address" : "Enable this address") : null,
			m.unsubscribe && can("organize") ? h("button", { type: "button", class: "link", onclick: unsubscribe }, m.alias ? "Unsubscribe and disable" : "Unsubscribe") : null,
		),
	);
}

/** The pill beside the subject of the open message. */
function showTier({ tier }) {
	const title = ui.detail.querySelector(".opened .title");
	title.querySelector(".pill")?.remove();
	if (tier) title.append(h("span", { class: `pill tint-${tierTint(tier)}` }, tierName(tier)));
}

function toolbar(row, key, m) {
	const organize = can("organize");
	const star = () => {
		const starred = m.labels.includes("STARRED");
		return iconButton(
			"star",
			starred ? "Unstar" : "Star",
			{
				"aria-pressed": String(starred),
				onclick: async (e) => {
					const was = m.labels;
					m.labels = starred ? was.filter((l) => l !== "STARRED") : [...was, "STARRED"];
					const next = star(); // at once; put back if the server refuses
					e.currentTarget.replaceWith(next);
					next.focus();
					try {
						await postMessage(key, "modify", starred ? { remove: ["STARRED"] } : { add: ["STARRED"] });
						forgetMessage(key);
						await refresh();
					} catch (err) {
						m.labels = was;
						next.replaceWith(star());
						coco.toast(err.message, { error: true });
					}
				},
			},
			starred,
		);
	};
	const menu = h("details", { class: "menu" });
	menu.append(
		h("summary", { class: "icon-btn", "aria-label": "Move to…", title: "Move to…" }, icon("move")),
		h(
			"div",
			{},
			tierChoices(async (tier) => {
				menu.open = false;
				forgetMessage(key);
				await setTier([row], tier);
				if (st.sel === key) showTier(st.rows.find((r) => keyOf(r) === key) ?? row);
			}),
		),
	);
	return h(
		"div",
		{ class: "tools", role: "toolbar", "aria-label": "Message" },
		back(),
		organize ? iconButton("archive", "Archive", { onclick: () => move("archive", [row]) }) : null,
		organize ? iconButton("trash", "Move to trash", { onclick: () => move("trash", [row]) }) : null,
		can("seen")
			? iconButton("unread", "Mark unread", {
					onclick: () => {
						forgetMessage(key);
						closeMessage();
						setSeen([row], false);
					},
				})
			: null,
		organize ? star() : null,
		organize ? menu : null,
	);
}

/** A message in full: its head, what comes with it, its body. */
function message(row, key, m) {
	const when = Date.parse(m.date) || row.internal_date;
	const subject = h("h1", { dir: "auto" }, m.subject || "(no subject)");
	const name = senderName(m.from) || "(no sender)";
	const address = senderEmail(m.from);
	const attachments = (m.attachments ?? []).map((a) =>
		h(
			"a",
			{ class: "file", download: true, href: `${messagePath(key)}/attachments/${encodeURIComponent(a.attachmentId)}` },
			icon("attach"),
			h("span", { class: "wrap" }, h("b", {}, a.filename), a.size ? h("span", { class: "muted small" }, fileSize(a.size)) : null),
			icon("download"),
		),
	);
	const [status, details] = m.delivery ? deliveryDetails(m) : [];
	const head = h(
		"header",
		{ class: "message-head" },
		h("div", { class: "title" }, subject),
		h(
			"div",
			{ class: "sender" },
			coco.avatar(name),
			h(
				"div",
				{ class: "who" },
				h("b", { class: "wrap", dir: "auto" }, name),
				address && address !== name.toLowerCase() ? h("div", { class: "muted small wrap" }, address) : null,
				recipients(m),
				status,
			),
			h("time", { class: "muted small", datetime: new Date(when).toISOString() }, fullDate(when)),
		),
		details,
		listStrip(row, key, m),
		attachments.length ? h("div", { class: "files" }, attachments) : null,
		m.invite ? inviteCard(m, st.me?.scopes ?? [], (action, body) => postMessage(key, `invite/${action}`, body)) : null,
	);
	return [head, translated(m, subject)];
}

/** Reply, Reply all where there is anyone else, and Forward. */
function answers(row, key, m) {
	const when = Date.parse(m.date) || row.internal_date, name = senderName(m.from || row.from_addr) || "(no sender)";
	const words = () => (m.text || plainText(m.html ?? "")).trim();
	const start = (d) => compose({ account: row.account_id, from: m.alias?.address, ...d });
	const reply = (to) => () =>
		start({
			...to,
			subject: /^re:/i.test(m.subject) ? m.subject : `Re: ${m.subject ?? ""}`,
			quote: { kind: "reply", name, head: `On ${fullDate(when)}, ${m.from ?? ""} wrote:`, text: words() },
			threadId: m.threadId,
			inReplyTo: m.messageId,
			references: m.references,
		});
	const forward = () =>
		start({
			subject: /^fwd?:/i.test(m.subject) ? m.subject : `Fwd: ${m.subject ?? ""}`,
			quote: { kind: "forward", name, text: words(), head: [`From: ${m.from ?? ""}`, `Date: ${fullDate(when)}`, `Subject: ${m.subject ?? ""}`, `To: ${m.to ?? ""}`, ...(m.cc ? [`Cc: ${m.cc}`] : [])].join("\n") },
			files: (m.attachments ?? []).map((a) => ({ id: crypto.randomUUID(), name: a.filename, type: a.mimeType, size: a.size ?? 0, source: { account: row.account_id, message: row.id, attachment: a.attachmentId } })),
		});
	return [
		h("button", { type: "button", onclick: reply({ to: m.reply.to }) }, icon("reply"), "Reply"),
		m.reply.all ? h("button", { type: "button", onclick: reply(m.reply.all) }, icon("users"), "Reply all") : null,
		h("button", { type: "button", "aria-label": "Forward", title: "Forward", onclick: forward }, icon("forward")),
	];
}

function draw(row, key, m) {
	const main = h("article", { class: "message opened" }, message(row, key, m));
	const scroller = h("div", { class: "reader" }, main);
	conversation = { key, account: row.account_id, scroller, main, others: new Map() };
	ui.detail.replaceChildren(toolbar(row, key, m), scroller, ...(can("send") ? [h("div", { class: "replybar" }, answers(row, key, m))] : []));
	showTier(row);
}
