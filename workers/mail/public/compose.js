// Writing a message: a window over the page, the whole screen on a phone. Plain text, as the server sends it.
import { api } from "./api.js";
import { accountById, st } from "./state.js";

const { h, icon } = coco;
const MAX_BYTES = 25 * 1024 * 1024;

const toBase64 = (file) =>
	new Promise((ok, no) => {
		const r = new FileReader();
		r.onload = () => ok(String(r.result).split(",")[1] || "");
		r.onerror = () => no(new Error(`${file.name} couldn't be read.`));
		r.readAsDataURL(file);
	});

/** d: { account, from, to, subject, text, threadId, inReplyTo } */
export function compose(d = {}) {
	const open = document.querySelector("dialog.compose");
	if (open) return open.querySelector("textarea").focus();
	const files = [];
	let sent = false;
	const address = { inputmode: "email", autocapitalize: "none", spellcheck: "false" };
	const input = (name, label, value = "", attrs = {}) =>
		h("label", { class: "line" }, h("span", { class: "muted" }, label), h("input", { class: "input", name, value, dir: "auto", autocomplete: "off", ...attrs }));
	// Cc and Bcc show once asked for, by a button at the end of the To line.
	const copies = [input("cc", "Cc", "", address), input("bcc", "Bcc", "", address)];

	// An own domain sends from any of its addresses, so that part is asked for; a reply keeps the one the mail came to.
	const start = d.account ?? st.account;
	const account = h("select", { class: "input", name: "account" }, st.accounts.map((a) => h("option", { value: a.id, selected: a.id === start }, a.email)));
	const local = h("input", { class: "input", name: "local", "aria-label": "Address before the @", placeholder: "address", autocapitalize: "none" });
	const localRow = h("div", { class: "line" }, h("span", { class: "muted" }, "Address"), local, h("span", { class: "muted" }, "@"));
	const domainChosen = () => accountById(Number(account.value))?.provider === "domain";
	const showLocal = () => (localRow.hidden = !!d.from || !domainChosen());
	account.onchange = showLocal;
	const from = d.from
		? h("div", { class: "line" }, h("span", { class: "muted" }, "From"), h("b", { class: "wrap" }, d.from))
		: [h("label", { class: "line", hidden: st.accounts.length < 2 && !domainChosen() }, h("span", { class: "muted" }, "From"), account), localRow];

	const list = h("div", { class: "files" });
	const drawFiles = () =>
		list.replaceChildren(
			...files.map((f, i) =>
				h(
					"span",
					{ class: "file" },
					icon("file"),
					h("span", { class: "wrap" }, h("b", {}, f.name), h("span", { class: "muted small" }, `${Math.max(1, Math.round(f.size / 1024))} KB`)),
					h("button", { type: "button", class: "icon-btn", "aria-label": `Remove ${f.name}`, title: "Remove", onclick: () => { files.splice(i, 1); drawFiles(); } }, icon("close")),
				),
			),
		);
	const add = (more) => {
		files.push(...more);
		drawFiles();
	};
	const pick = h("input", { type: "file", multiple: true, hidden: true, onchange: () => { add(pick.files); pick.value = ""; } });
	const text = h("textarea", { class: "input", name: "text", "aria-label": "Message", placeholder: "Write your message", rows: 10, dir: "auto" }, d.text ?? "");
	const problem = h("p", { class: "error wrap", role: "alert", hidden: true });
	const say = (message) => {
		problem.textContent = message;
		problem.hidden = !message;
	};
	const sendLabel = h("span", {}, "Send");
	const sendButton = h("button", { class: "btn primary" }, icon("send"), sendLabel);

	const form = h(
		"form",
		{ class: "stack" },
		from,
		input("to", "To", d.to ?? "", address),
		copies,
		input("subject", "Subject", d.subject ?? ""),
		text,
		list,
		problem,
		h("div", { class: "actions" }, sendButton, h("button", { type: "button", class: "icon-btn", "aria-label": "Attach files", title: "Attach files", onclick: () => pick.click() }, icon("attach")), h("button", { type: "button", class: "icon-btn discard", "aria-label": "Discard", title: "Discard", onclick: () => window_.querySelector("[aria-label=Close]").click() }, icon("trash")), pick),
	);
	for (const c of copies) c.hidden = true;
	const more = h("button", { type: "button", class: "link", onclick: () => { for (const c of copies) c.hidden = false; more.remove(); copies[0].querySelector("input").focus(); } }, "Cc Bcc");
	form.elements.namedItem("to").after(more);
	const value = (name) => form.elements.namedItem(name).value;
	const written = () => text.value !== (d.text ?? "") || files.length || value("cc") || value("bcc") || value("to") !== (d.to ?? "") || value("subject") !== (d.subject ?? "");

	showLocal();
	const window_ = coco.modal({
		title: d.inReplyTo || d.threadId ? "Reply" : "New message",
		cls: "compose sheet",
		docked: true,
		body: form,
		mayClose: async () => sent || !written() || (await coco.confirm("Discard this message? What you wrote is not saved.", "Discard")),
	});

	form.onsubmit = async (e) => {
		e.preventDefault();
		if (sendButton.disabled) return;
		const chosen = d.from ? start : Number(value("account"));
		const domain = accountById(chosen);
		const sender = d.from ?? (domain?.provider === "domain" ? `${local.value.trim()}@${domain.email}` : undefined);
		if (!value("to").trim() && !value("cc").trim() && !value("bcc").trim()) return say("Add someone to send it to.");
		if (sender?.startsWith("@")) return say(`Which address @${domain.email} should it come from?`);
		if (files.reduce((n, f) => n + f.size, 0) > MAX_BYTES) return say("The attachments are over 25 MB in total.");
		say("");
		sendButton.disabled = true;
		sendLabel.textContent = "Sending…";
		try {
			const attachments = await Promise.all(files.map(async (f) => ({ filename: f.name, mimeType: f.type || "application/octet-stream", data: await toBase64(f) })));
			await api("/api/send", {
				method: "POST",
				json: {
					account: chosen,
					from: sender,
					to: value("to"),
					cc: value("cc") || undefined,
					bcc: value("bcc") || undefined,
					subject: value("subject"),
					text: text.value,
					// A conversation belongs to its own mailbox; sent from another, the reply starts one there.
					threadId: chosen === start ? d.threadId : undefined,
					inReplyTo: d.inReplyTo,
					attachments: attachments.length ? attachments : undefined,
				},
			});
			sent = true;
			window_.close();
			coco.toast("Sent");
		} catch (error) {
			say(error.message);
			sendButton.disabled = false;
			sendLabel.textContent = "Send";
		}
	};
	window_.addEventListener("keydown", (e) => {
		if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
			e.preventDefault();
			form.requestSubmit();
		}
	});
	window_.ondragover = (e) => e.dataTransfer.types.includes("Files") && e.preventDefault();
	window_.ondrop = (e) => {
		if (!e.dataTransfer.files.length) return;
		e.preventDefault();
		add(e.dataTransfer.files);
	};
	(d.to ? text : form.elements.namedItem("to")).focus();
}
