// Connecting a mailbox: Google and Microsoft by their own pages, Proton and IMAP by a form here, a domain by its name.
import { api, attempt } from "./api.js";
import { goTo, loadAccounts } from "./nav.js";
import { openSettings } from "./settings.js";
import { errorLine, spinner } from "./shell.js";

const { h } = coco;

/** The ways to add a mailbox; an own domain is the owner's to add. */
export const connectButtons = (withDomain = true) => [
	h("a", { class: "btn", href: "/auth/google/connect" }, "Google"),
	h("a", { class: "btn", href: "/auth/microsoft/connect" }, "Microsoft"),
	h("button", { type: "button", class: "btn", onclick: () => connectProton() }, "Proton"),
	h("button", { type: "button", class: "btn", onclick: () => connectImap() }, "Other (IMAP)"),
	withDomain ? h("button", { type: "button", class: "btn", onclick: addDomain }, "Your domain") : null,
];

export function reconnect(a) {
	if (a.provider === "proton") connectProton(a.email);
	else if (a.provider === "imap") connectImap(a.email);
	else location.href = `/auth/${a.provider === "microsoft" ? "microsoft" : "google"}/connect?hint=${encodeURIComponent(a.email)}`;
}

async function connected(dialog, account) {
	dialog.close();
	await loadAccounts();
	coco.toast("Connected");
	await goTo({ account });
}

const field = (label, attrs) => h("label", { class: "field" }, h("span", {}, label), h("input", { class: "input", ...attrs }));

/** A form of a window: what it asks for, what went wrong, and its button. */
const step = (problem, submit, run, ...fields) =>
	h(
		"form",
		{
			class: "stack",
			onsubmit: (e) => {
				e.preventDefault();
				run(new FormData(e.target));
			},
		},
		fields,
		problem ? errorLine(problem) : null,
		h("button", { class: "btn primary" }, submit),
	);

/** Proton's sign-in: password, a CAPTCHA (solved on Proton's page), the 2FA code. Nothing but the session is kept. */
function connectProton(email = "") {
	const body = h("div", {});
	const dialog = coco.modal({ title: "Connect Proton Mail", body });
	const show = (content) => {
		body.replaceChildren(content);
		body.querySelector("input")?.focus();
	};
	const form = (problem) =>
		show(
			step(
				problem,
				"Connect",
				(data) => {
					email = data.get("email");
					send({ email, password: data.get("password") });
				},
				field("Proton email", { name: "email", type: "email", autocomplete: "username", value: email, required: true }),
				field("Proton password", { name: "password", type: "password", autocomplete: "current-password", required: true }),
				h("p", { class: "muted small" }, "Used once to unlock your mailbox keys. Your password is not stored; only the unlocked session is, encrypted."),
			),
		);
	const send = async (json) => {
		show(spinner("Talking to Proton…"));
		let r;
		try {
			r = await api("/api/proton/login", { method: "POST", json });
		} catch (e) {
			return form(e.message);
		}
		if (r.status === "ok") return connected(dialog, r.accountId);
		if (r.status === "captcha")
			return show(
				h(
					"div",
					{ class: "stack" },
					h("p", {}, "Proton wants a CAPTCHA for this new login (once per account)."),
					/^https:/.test(r.url) ? h("a", { class: "btn primary", href: r.url, target: "_blank", rel: "noopener" }, "1. Open the CAPTCHA") : null,
					h("p", {}, "Solve it, come back here, then:"),
					h("button", { type: "button", class: "btn", onclick: () => send({ id: r.id }) }, "2. I solved it"),
				),
			);
		if (r.status === "2fa")
			return show(
				step("", "Continue", (data) => send({ id: r.id, code: data.get("code") }), field("Two-factor code", { name: "code", inputmode: "numeric", autocomplete: "one-time-code", required: true })),
			);
		form(r.message);
	};
	form();
}

function connectImap(email = "") {
	const body = h("div", {});
	const dialog = coco.modal({ title: "Connect other email (IMAP)", body });
	const form = (problem, v = { email }) => {
		const text = (label, name, value, attrs = {}) => field(label, { name, value: value ?? "", ...attrs });
		body.replaceChildren(
			step(
				problem,
				"Connect",
				send,
				text("Email address", "email", v.email, { type: "email", autocomplete: "username", required: true }),
				text("Password (Gmail, Outlook, Yahoo and iCloud need an app password)", "password", "", { type: "password", autocomplete: "current-password", required: true }),
				h(
					"details",
					{ open: !!v.host },
					h("summary", {}, "Server settings (usually found by themselves)"),
					h(
						"div",
						{ class: "stack" },
						text("IMAP server", "host", v.host, { placeholder: "imap.example.com" }),
						text("IMAP port", "port", v.port, { inputmode: "numeric", placeholder: "993" }),
						text("Login name, if not the email address", "username", v.username),
						text("SMTP server", "smtpHost", v.smtpHost, { placeholder: "smtp.example.com" }),
						text("SMTP port", "smtpPort", v.smtpPort, { inputmode: "numeric", placeholder: "465 or 587" }),
					),
				),
				h("p", { class: "muted small" }, "Checked for new mail every 2 minutes (no push). The password is stored encrypted."),
			),
		);
		body.querySelector("input").focus();
	};
	const send = async (data) => {
		const text = (name) => data.get(name).trim() || undefined;
		const port = (name) => (text(name) ? Number(text(name)) : undefined);
		const json = { email: text("email"), password: data.get("password"), host: text("host"), port: port("port"), username: text("username"), smtpHost: text("smtpHost"), smtpPort: port("smtpPort") };
		if (json.port === 143) json.security = "starttls";
		if (json.smtpPort === 587) json.smtpSecurity = "starttls";
		body.replaceChildren(spinner("Connecting…"));
		try {
			const r = await api("/api/imap/connect", { method: "POST", json });
			if (r.status === "ok") return connected(dialog, r.accountId);
			form(r.message, json);
		} catch (e) {
			form(e.message, json);
		}
	};
	form();
}

async function addDomain() {
	const data = await coco.dialog({
		title: "Receive mail for your domain",
		body: [h("p", { class: "muted" }, "Its Cloudflare Email Routing must point at this worker."), field("Domain, for example example.org", { name: "domain", required: true, autocapitalize: "none" })],
		action: "Add",
	});
	if (!data) return;
	await attempt(async () => {
		await api("/api/domains", { method: "POST", json: { domain: data.get("domain") } });
		await loadAccounts();
		openSettings();
	});
}
