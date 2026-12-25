// Writing a message: a window over the page, the whole screen on a phone. Plain text, as the server sends it.
import { attempt } from "./api.js";
import { DraftSaver, isOffline } from "./drafts.js";
import { accountById, st } from "./state.js";
import { loadPeople, suggestPeople } from "./suggest.js";

const { h, icon } = coco;
const MAX_BYTES = 25 * 1024 * 1024;
const FIELDS = ["to", "cc", "bcc", "subject"];

let current = null; // the draft being written
export const openDraftId = () => current?.id;

/**
 * d: what is there to begin with: { account, from, to, cc, bcc, subject, text, threadId, inReplyTo, references, files }, all
 * optional, and for a draft that was saved its { id, rev, error } too. A file is { id, name, type, size, source | blob }.
 */
export function compose(d = {}) {
	const open = document.querySelector("dialog.compose");
	if (open) {
		if (!d.id || d.id === openDraftId()) return open.querySelector("textarea").focus();
		return coco.toast("Close the message you are writing first.");
	}
	if (["queued", "waiting"].includes(d.state)) return attempt(async () => compose({ ...(await new DraftSaver(d).cancel()), state: "draft" })); // opened to be changed
	if (d.state === "sending") return coco.toast("This one is being sent.");
	loadPeople();
	const saver = (current = new DraftSaver(d));
	const files = (saver.files = [...(d.files ?? [])]);
	let over = false; // sent or discarded: nothing more is saved
	const address = { inputmode: "email", autocapitalize: "none", spellcheck: "false" };
	const input = (name, label, attrs = {}) => {
		const field = h("input", { class: "input", name, value: d[name] ?? "", dir: "auto", autocomplete: "off", ...attrs });
		return h("div", { class: "line" }, h("label", { class: "muted", for: (field.id = `compose-${name}`) }, label), field, attrs === address ? suggestPeople(field) : null);
	};
	// Cc and Bcc show once asked for, by a button at the end of the To line.
	const copies = [input("cc", "Cc", address), input("bcc", "Bcc", address)];

	// An own domain sends from any of its addresses, so that part is asked for; a reply has the one the mail came to.
	const start = d.account ?? st.account ?? st.accounts[0]?.id;
	const account = h("select", { class: "input", name: "account" }, st.accounts.map((a) => h("option", { value: a.id, selected: a.id === start }, a.email)));
	const local = h("input", { class: "input", name: "local", "aria-label": "Address before the @", placeholder: "address", autocapitalize: "none", value: d.from?.split("@")[0] ?? "" });
	const chosen = () => accountById(Number(account.value));
	const localRow = h("div", { class: "line" }, h("span", { class: "muted" }, "Address"), local, h("span", { class: "muted" }, "@"));
	const showLocal = () => (localRow.hidden = chosen()?.provider !== "domain");
	account.addEventListener("change", showLocal);
	showLocal();

	const list = h("div", { class: "files" });
	const drawFiles = () =>
		list.replaceChildren(
			...files.map((f, i) =>
				h(
					"span",
					{ class: "file" },
					icon("file"),
					h("span", { class: "wrap" }, h("b", {}, f.name), h("span", { class: "muted small" }, `${Math.max(1, Math.round(f.size / 1024))} KB`)),
					h("button", { type: "button", class: "icon-btn", "aria-label": `Remove ${f.name}`, title: "Remove", onclick: () => { files.splice(i, 1); drawFiles(); changed(); } }, icon("close")),
				),
			),
		);
	const add = (more) => {
		files.push(...[...more].map((blob) => ({ id: crypto.randomUUID(), name: blob.name, type: blob.type || "application/octet-stream", size: blob.size, blob })));
		drawFiles();
		changed();
	};
	const pick = h("input", { type: "file", multiple: true, hidden: true, onchange: () => { add(pick.files); pick.value = ""; } });
	const text = h("textarea", { class: "input", name: "text", "aria-label": "Message", placeholder: "Write your message", rows: 10, dir: "auto" }, d.text ?? "");
	const problem = h("p", { class: "error wrap", role: "alert", hidden: true });
	const say = (message) => {
		problem.textContent = message;
		problem.hidden = !message;
	};
	if (d.error) say(`This wasn't sent: ${d.error}`);
	const saved = h("span", { class: "muted small", role: "status" }, d.id ? "Saved" : "");
	const sendLabel = h("span", {}, "Send");
	const sendButton = h("button", { class: "btn primary" }, icon("send"), sendLabel);
	const discard = h("button", { type: "button", class: "icon-btn discard", "aria-label": "Discard", title: "Discard" }, icon("trash"));

	const form = h(
		"form",
		{ class: "stack" },
		h("label", { class: "line", hidden: st.accounts.length < 2 && chosen()?.provider !== "domain" }, h("span", { class: "muted" }, "From"), account),
		localRow,
		input("to", "To", address),
		copies,
		input("subject", "Subject"),
		text,
		list,
		problem,
		h("div", { class: "actions" }, sendButton, h("button", { type: "button", class: "icon-btn", "aria-label": "Attach files", title: "Attach files", onclick: () => pick.click() }, icon("attach")), saved, discard, pick),
	);
	const field = (name) => form.elements.namedItem(name);
	const more = h("button", { type: "button", class: "link", onclick: () => { for (const c of copies) c.hidden = false; more.remove(); field("cc").focus(); } }, "Cc Bcc");
	if (!d.cc && !d.bcc) {
		for (const c of copies) c.hidden = true;
		field("to").after(more);
	}
	drawFiles();

	const content = () => {
		const a = chosen(), here = a?.id === start;
		return {
			account: a?.id ?? null,
			from: a?.provider === "domain" && local.value.trim() ? `${local.value.trim()}@${a.email}` : null,
			...Object.fromEntries(FIELDS.map((name) => [name, field(name).value])),
			text: text.value,
			// A conversation belongs to its own mailbox; sent from another, the reply starts one there.
			threadId: (here && d.threadId) || null,
			inReplyTo: d.inReplyTo ?? null,
			references: d.references ?? null,
			files: files.map(({ id, name, type, size, source }) => ({ id, name, type, size, ...(source ? { source } : {}) })),
		};
	};
	// Saved from the first change on: a reply that was only opened leaves nothing behind.
	let touched = !!d.id, last = JSON.stringify(content());
	const changed = () => {
		const now = content();
		if (over || JSON.stringify(now) === last) return;
		last = JSON.stringify(now);
		touched = true;
		saved.textContent = "";
		saver.changed(now, (state) => (saved.textContent = state));
	};
	form.addEventListener("input", changed);
	form.addEventListener("change", changed);

	const isEmpty = () => !files.length && FIELDS.every((name) => !field(name).value.trim()) && !text.value.trim();
	const window_ = coco.modal({
		title: d.inReplyTo ? "Reply" : "New message",
		cls: "compose sheet",
		docked: true,
		body: form,
		mayClose: async () => {
			if (over || !touched) return true;
			over = true;
			if (isEmpty()) {
				attempt(() => saver.discard());
				return true;
			}
			saver.save(content()).then(() => coco.toast("Saved in Drafts"), (e) => coco.toast(isOffline(e) ? "No connection. The draft is kept in this browser." : e.message, { error: !isOffline(e) }));
			return true;
		},
	});
	window_.addEventListener("close", (e) => e.target === window_ && (current = null));

	discard.onclick = async () => {
		if (touched && !isEmpty() && !(await coco.confirm("Discard this message?", "Discard"))) return;
		over = true;
		window_.close();
		if (touched) attempt(() => saver.discard());
	};

	const undo = () =>
		attempt(async () => {
			const back = await saver.cancel();
			// The files that were just picked are still here.
			compose({ ...back, state: "draft", files: back.files.map((f) => files.find((x) => x.id === f.id) ?? f) });
		});
	form.onsubmit = async (e) => {
		e.preventDefault();
		if (sendButton.disabled) return;
		const mail = content();
		if (!mail.to.trim() && !mail.cc.trim() && !mail.bcc.trim()) return say("Add someone to send it to.");
		if (chosen()?.provider === "domain" && !mail.from) return say(`Which address @${chosen().email} should it come from?`);
		if (files.reduce((n, f) => n + f.size, 0) > MAX_BYTES) return say("The attachments are over 25 MB in total.");
		say("");
		sendButton.disabled = true;
		sendLabel.textContent = "Sending…";
		try {
			await saver.send(mail);
			over = true;
			window_.close();
			coco.toast("Sending…", { action: "Undo", run: undo });
		} catch (error) {
			if (isOffline(error) && !files.some((f) => f.blob && !saver.uploaded.has(f.id))) {
				over = true;
				saver.sendLater(mail);
				window_.close();
				return coco.toast("No connection. It goes out when you are back online.", { action: "Undo", run: undo });
			}
			say(isOffline(error) ? "No connection. The files can't be sent yet." : error.message);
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
	(d.to ? text : field("to")).focus();
	if (d.to) text.setSelectionRange(0, 0); // over what is quoted
}
