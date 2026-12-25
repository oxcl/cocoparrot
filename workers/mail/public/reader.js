// The reading pane: one message, what can be done with it, its attachments and its translation.
import { DocumentTranslation, TranslateClient, TranslationPrefs, translateBar, translatingPill } from "/translate/translate.js";
import { api, attempt, fetchMessage, forgetMessage, messagePath, postMessage } from "./api.js";
import { compose } from "./compose.js";
import { fullDate } from "./dates.js";
import { inviteCard } from "./invite.js";
import { DELIVERY, focusRow, markOpen, move, refresh, renderList, setSeen, setStarred, setTier, tick, tierChoices } from "./list.js";
import { loadViews } from "./nav.js";
import { senderEmail, senderName } from "./people.js";
import { openSettings } from "./settings.js";
import { emptyState, errorLine, goBack, iconButton, showDetail, showList, spinner, ui } from "./shell.js";
import { can, keyOf, st, tierName, tierTint } from "./state.js";

const { h, icon } = coco;

export const trPrefs = new TranslationPrefs();
const trClient = new TranslateClient((json) => api("/api/translate/document", { method: "POST", json }));

/** The reading pane with nothing in it. */
export function showBlank() {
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
	const loading = () => ui.detail.replaceChildren(h("div", { class: "tools" }, back()), spinner());
	loading(); // never leave the previous message on screen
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
	if (m.labels.includes("UNREAD") && can("seen")) {
		m.labels = m.labels.filter((l) => l !== "UNREAD");
		row.unread = 0;
		renderList();
		postMessage(key, "seen", { seen: true }).then(loadViews).then(renderList).catch(() => {});
	}
}

/**
 * Mail is written for a white page. It gets the panel's colour instead, and in dark mode it is turned to light on dark:
 * inverted, with its images turned back, as in the Android app. A mail that brings its own background keeps it.
 */
const LOOK = () =>
	matchMedia("(prefers-color-scheme:dark)").matches
		? "html{background:#c8c5c2;color:#37290a;filter:invert(1) hue-rotate(180deg)}img,picture,video{filter:invert(1) hue-rotate(180deg)}"
		: "html{background:#fbf1c7;color:#3c3836}";

/**
 * A mail's body, the original or its translation: HTML in the sandboxed frame, plain text as text.
 * Defence in depth on top of server-side sanitizing: no scripts (sandbox), no same-origin, only our own image copies,
 * inline CSS only. allow-popups lets links open in a NEW tab that cannot reach the app (noopener).
 */
function mailBody({ html, text }) {
	if (!html) return h("pre", { class: "mail-text", dir: "auto" }, text ?? "");
	const frame = h("iframe", { class: "mail-frame", title: "Message", referrerpolicy: "no-referrer", sandbox: "allow-popups allow-popups-to-escape-sandbox" });
	frame.srcdoc = `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src ${location.origin} data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'"><meta name="viewport" content="width=device-width,initial-scale=1"><style>${LOOK()}html{-webkit-text-size-adjust:100%}body{margin:12px;overflow-wrap:anywhere;font-family:system-ui,sans-serif}img{max-width:100%;height:auto}</style>${html}`;
	return frame;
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
	const first = (m.to || m.cc).split(",")[0];
	return h("details", { class: "muted small wrap" }, h("summary", {}, `to ${first} and others`), h("div", { dir: "auto" }, all));
}

function deliveryDetails(m) {
	const box = h(
		"div",
		{ class: "notes stacked", id: "delivery", hidden: true },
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
			"aria-controls": "delivery",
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
			if (st.sel === key) await openMessage(row);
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
			if (st.sel === key) await openMessage(row);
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
	const title = ui.detail.querySelector(".message-head .title");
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

function draw(row, key, m) {
	// Actions work on the row the list holds; a row from search or an older page may have left it.
	row.labels ??= m.labels;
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
	const forward = () =>
		compose({
			account: row.account_id,
			from: m.alias?.address,
			subject: /^fwd:/i.test(m.subject) ? m.subject : `Fwd: ${m.subject ?? ""}`,
			text: [
				"\n\n---------- Forwarded message ----------",
				`From: ${m.from ?? ""}`,
				`Date: ${fullDate(when)}`,
				`Subject: ${m.subject ?? ""}`,
				`To: ${m.to ?? ""}`,
				...(m.attachments?.length ? [`Files not included: ${m.attachments.map((a) => a.filename).join(", ")}`] : []),
				`\n${m.text || plainText(m.html ?? "")}`,
			].join("\n"),
		});
	const reply = () =>
		compose({
			account: row.account_id,
			from: m.alias?.address,
			to: m.from,
			subject: /^re:/i.test(m.subject) ? m.subject : `Re: ${m.subject ?? ""}`,
			threadId: m.threadId,
			inReplyTo: m.messageId,
		});
	ui.detail.replaceChildren(
		toolbar(row, key, m),
		h("div", { class: "reader" }, head, translated(m, subject)),
		...(can("send") ? [h("div", { class: "replybar" }, h("button", { type: "button", onclick: reply }, icon("reply"), "Reply"), h("button", { type: "button", "aria-label": "Forward", title: "Forward", onclick: forward }, icon("forward")))] : []),
	);
	showTier(row);
}
