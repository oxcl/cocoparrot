// Coco account console. Plain JavaScript, no inline script (strict CSP). The look and the helpers in `coco` (icons,
// dialogs, toasts) are the suite's /coco.css and /coco.js (packages/web-ui).
// Tokens live in memory only: reloading the page signs you out. Every DOM node is built with textContent, never HTML.
"use strict";

const APP = "console";
const USERNAME = "[a-z0-9][a-z0-9._\\-]{2,63}";
const CLIENT = { kind: "web", name: "Coco account console" };

let tokens = null; // { accessToken, refreshToken }
let me = null; // { user, session }
let refreshing = null;

const $ = (id) => document.getElementById(id);
const { h } = coco;

const when = (ms) => (ms ? new Date(ms).toLocaleString() : "—");

class ApiError extends Error {
	constructor(status, body) {
		super(body?.message || body?.error || `HTTP ${status}`);
		this.status = status;
		this.body = body || {};
	}
}

async function raw(method, path, body, token) {
	const headers = {};
	if (body !== undefined) headers["Content-Type"] = "application/json";
	if (token) headers.Authorization = `Bearer ${token}`;
	const res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), credentials: "omit", cache: "no-store" });
	const text = await res.text();
	const json = text ? JSON.parse(text) : null;
	if (!res.ok) throw new ApiError(res.status, json);
	return json;
}

async function refresh() {
	refreshing ??= raw("POST", "/v1/token", { refreshToken: tokens.refreshToken })
		.then((t) => (tokens = { accessToken: t.accessToken, refreshToken: t.refreshToken }))
		.finally(() => (refreshing = null));
	return refreshing;
}

/** Thrown once the sign-in page, which says so itself, is already there. */
class SessionEnded extends Error {}

/** An authenticated call; refreshes the access token once on 401. */
async function api(method, path, body) {
	if (!tokens) throw new ApiError(401, { error: "unauthenticated" });
	try {
		return await raw(method, path, body, tokens.accessToken);
	} catch (e) {
		if (!(e instanceof ApiError) || e.status !== 401 || e.body.error !== "unauthenticated") throw e;
		try {
			await refresh();
		} catch {
			signedOut("Your session ended. Sign in again.");
			throw new SessionEnded();
		}
		return raw(method, path, body, tokens.accessToken);
	}
}

const errorLine = (msg) => h("p", { class: "error", role: "alert" }, msg);

/** Runs a form's or button's action. What goes wrong stays in the form, above its fields; for a button it is a toast. */
function guard(fn) {
	return async (ev) => {
		ev?.preventDefault?.();
		coco.toast("");
		const form = ev?.type === "submit" ? ev.target : null;
		form?.querySelector("[role=alert]")?.remove();
		try {
			await fn(ev);
		} catch (e) {
			if (e instanceof SessionEnded) return;
			const msg = e.message || String(e);
			if (form?.isConnected) form.querySelector(".field, .form-row").before(errorLine(msg));
			else coco.toast(msg, { error: true });
		}
	};
}

const field = (form, name) => form.elements.namedItem(name).value;

const input = (name, attrs = {}) => h("input", { class: "input", type: "text", name, required: true, ...attrs });
const password = (name, autocomplete, attrs = {}) => input(name, { type: "password", autocomplete, ...attrs });
const labelled = (label, control) => h("label", { class: "field" }, h("span", {}, label), control);
const button = (label, attrs = {}) => h("button", { class: "btn", type: "button", ...attrs }, label);
const submit = (label, cls = "btn primary") => h("button", { class: cls }, label);
const brand = () => h("span", { class: "brand" }, coco.icon("key"), "Coco account");
const secret = (text) => h("code", { class: "secret" }, text);

// ------------------------------------------------------------ sign-in

function signedOut(error) {
	tokens = null;
	me = null;
	section = "account";
	renderLogin(error);
}

/** The one card of a signed-out page. */
function gate(lead, form) {
	$("app").replaceChildren(h("main", { class: "gate" }, h("div", { class: "card stack" }, brand(), h("p", { class: "lead" }, lead), form)));
	form.querySelector("[autofocus]")?.focus();
}

function renderLogin(error) {
	gate(
		"Sign in to manage your Coco account",
		h(
			"form",
			{
				class: "stack",
				onsubmit: guard(async (ev) => {
					const f = ev.target;
					const r = await raw("POST", "/v1/login", { username: field(f, "username"), password: field(f, "password"), app: APP, client: CLIENT });
					if (r.mfaRequired) return renderMfa(r.mfaToken);
					await signedIn(r);
				}),
			},
			error ? errorLine(error) : null,
			labelled("Username", input("username", { autocomplete: "username", autocapitalize: "none", autofocus: true })),
			labelled("Password", password("password", "current-password")),
			submit("Sign in"),
		),
	);
}

/**
 * First-time setup, reached through https://auth…/#setup=<SETUP_TOKEN> (the fragment never leaves the browser): creates
 * the one owner account, then signs in. The server refuses for good once an owner exists.
 */
function renderSetup(setupToken) {
	gate(
		"Create the owner account. Password: at least 12 characters, not containing the username.",
		h(
			"form",
			{
				class: "stack",
				onsubmit: guard(async (ev) => {
					const f = ev.target;
					const username = field(f, "username").trim().toLowerCase();
					const pw = field(f, "password");
					if (pw !== field(f, "confirm")) throw new Error("The two passwords differ.");
					await raw("POST", "/v1/setup", { setupToken, username, password: pw });
					history.replaceState(null, "", location.pathname);
					const r = await raw("POST", "/v1/login", { username, password: pw, app: APP, client: CLIENT });
					if (r.mfaRequired) return renderMfa(r.mfaToken);
					section = "mfa";
					await signedIn(r);
					coco.toast("Owner account created. Turn on two-step verification now.");
				}),
			},
			labelled("Username", input("username", { autocomplete: "username", autocapitalize: "none", pattern: USERNAME, autofocus: true })),
			labelled("Password", password("password", "new-password", { minlength: 12 })),
			labelled("Password again", password("confirm", "new-password", { minlength: 12 })),
			submit("Create owner"),
		),
	);
}

function renderMfa(mfaToken) {
	gate(
		"Enter the 6-digit code from your authenticator app, or a recovery code.",
		h(
			"form",
			{
				class: "stack",
				onsubmit: guard(async (ev) => {
					await signedIn(await raw("POST", "/v1/login/mfa", { mfaToken, code: field(ev.target, "code") }));
				}),
			},
			labelled("Code", input("code", { autocomplete: "one-time-code", autofocus: true })),
			submit("Continue"),
		),
	);
}

async function signedIn(r) {
	tokens = { accessToken: r.accessToken, refreshToken: r.refreshToken };
	await render();
}

const signOut = guard(async () => {
	try {
		if (tokens) await raw("POST", "/v1/logout", { refreshToken: tokens.refreshToken });
	} finally {
		signedOut();
		coco.toast("Signed out.");
	}
});

// ------------------------------------------------------------ signed in

/** The sidebar. Each section draws its cards from fresh data; `ownerOnly` ones are for the owner. */
const SECTIONS = {
	account: { label: "Account", icon: "user", draw: accountSection },
	mfa: { label: "Two-step verification", icon: "shield", draw: mfaSection },
	sessions: { label: "Where you're signed in", icon: "devices", draw: sessionsSection },
	keys: { label: "API keys", icon: "key", draw: keysSection },
	users: { label: "Users", icon: "users", draw: usersSection, ownerOnly: true },
};
let section = "account";

/** Draws the open section with fresh data; `notice` (a new key or password) stands at its top. */
async function render(notice) {
	me = await api("GET", "/v1/me");
	const cards = await SECTIONS[section].draw();
	const navItem = (label, icon, attrs) => h("button", { type: "button", class: "nav-item", ...attrs }, coco.icon(icon), h("span", {}, label));
	const nav = Object.entries(SECTIONS)
		.filter(([, s]) => !s.ownerOnly || me.user.kind === "owner")
		.map(([id, s]) =>
			navItem(s.label, s.icon, {
				"aria-current": id === section ? "page" : null,
				onclick: guard(async () => {
					section = id;
					await render();
					// On narrow screens the sidebar has closed, so its button takes the focus.
					$("app").querySelector(".side [aria-current]").focus();
					if (document.activeElement === document.body) $("app").querySelector(".nav-toggle summary").focus();
				}),
			}),
		);
	$("app").replaceChildren(
		h(
			"div",
			{ class: "shell" },
			h(
				"aside",
				{ class: "side" },
				brand(),
				h("nav", { "aria-label": "Coco account" }, h("div", { class: "nav-group" }, nav), h("div", { class: "nav-group" }, navItem("Sign out", "signout", { onclick: signOut }))),
			),
			h(
				"div",
				{ class: "main" },
				h(
					"header",
					{ class: "topbar" },
					h("details", { class: "nav-toggle" }, h("summary", { class: "icon-btn", "aria-label": "Menu" }, coco.icon("menu"))),
					brand(),
					h("span", { class: "muted who" }, `${me.user.username} (${me.user.kind})`),
				),
				h("main", { class: "page" }, h("h1", {}, SECTIONS[section].label), notice, cards),
			),
		),
	);
}

const card = (title, ...children) => h("section", { class: "card" }, title ? h("h2", {}, title) : null, ...children);
const pill = (text) => h("span", { class: "pill" }, text);

/** One thing in a card: its facts, and what can be done with it. */
const item = (title, facts, ...actions) =>
	h(
		"div",
		{ class: "item" },
		h("div", { class: "item-main" }, h("b", {}, title), facts.map((f) => h("div", { class: "muted" }, f))),
		h("div", { class: "actions" }, actions),
	);

/** Something shown this once: a new key or password. */
const once = (text, value) => card("Copy it now", h("div", { class: "stack" }, h("p", {}, text), secret(value)));

function accountSection() {
	const u = me.user;
	const facts = card(null, item(u.username, [`Kind: ${u.kind}`, `Apps: ${u.apps.join(", ") || "none"}`, `Since ${when(u.createdAt)}`]));
	if (u.kind === "agent") return [facts, h("p", { class: "muted" }, "Agents have no password.")];
	const form = h(
		"form",
		{
			class: "stack",
			onsubmit: guard(async (ev) => {
				const f = ev.target;
				if (field(f, "newPassword") !== field(f, "repeat")) throw new Error("The new passwords don't match.");
				await api("POST", "/v1/password", { currentPassword: field(f, "currentPassword"), newPassword: field(f, "newPassword") });
				await render();
				coco.toast("Password changed. Your other sessions were signed out.");
			}),
		},
		labelled("Current password", password("currentPassword", "current-password")),
		labelled("New password (12+ characters)", password("newPassword", "new-password", { minlength: 12 })),
		labelled("New password again", password("repeat", "new-password", { minlength: 12 })),
		h("div", { class: "actions" }, submit("Change password")),
	);
	return [facts, card("Password", form)];
}

function mfaSection() {
	if (me.user.kind === "agent") return card(null, h("div", { class: "stack" }, h("p", { class: "muted" }, "Not for agents.")));
	if (me.user.mfa)
		return card(
			"On",
			h("p", {}, "Sign-ins ask for a code from your authenticator app (or a recovery code)."),
			h(
				"form",
				{
					class: "stack divided",
					onsubmit: guard(async (ev) => {
						await api("POST", "/v1/mfa/totp/disable", { password: field(ev.target, "password"), code: field(ev.target, "code") });
						await render();
						coco.toast("Two-step verification is off.");
					}),
				},
				h("h3", {}, "Turn it off"),
				labelled("Password", password("password", "current-password")),
				labelled("Code", input("code", { autocomplete: "one-time-code" })),
				h("div", { class: "actions" }, submit("Turn off", "btn danger")),
			),
		);
	const sec = card(
		"Off",
		h("p", {}, "With it on, signing in also asks for a code from an app on your phone, so a stolen password isn't enough."),
		h("div", { class: "stack" }, h("div", { class: "actions" }, button("Set up", { class: "btn primary", onclick: guard(async () => mfaSetup(sec)) }))),
	);
	return sec;
}

async function mfaSetup(sec) {
	const s = await api("POST", "/v1/mfa/totp/setup");
	const form = h(
		"form",
		{
			class: "stack",
			onsubmit: guard(async (ev) => {
				const r = await api("POST", "/v1/mfa/totp/confirm", { code: field(ev.target, "code") });
				sec.replaceChildren(
					h("h2", {}, "Two-step verification is on"),
					h(
						"div",
						{ class: "stack" },
						h("p", {}, "Save these recovery codes somewhere safe. Each works once if you lose your phone. They are not shown again."),
						secret(r.recoveryCodes.join("\n")),
						h("div", { class: "actions" }, button("Done", { class: "btn primary", onclick: guard(() => render()) })),
					),
				);
			}),
		},
		h("p", {}, "Add this account to your authenticator app with the secret (or open the otpauth link on the phone), then enter the 6-digit code it shows."),
		secret(s.secret),
		secret(s.otpauthUri),
		labelled("Code", input("code", { inputmode: "numeric", autocomplete: "one-time-code" })),
		h("div", { class: "actions" }, submit("Turn on")),
	);
	sec.replaceChildren(h("h2", {}, "Set up two-step verification"), form);
}

async function sessionsSection() {
	const { sessions } = await api("GET", "/v1/sessions");
	return card(
		null,
		sessions.map((s) =>
			item(
				s.clientName,
				[`${s.app} · ${s.clientKind}`, `Signed in ${when(s.createdAt)}`, `Last used ${when(s.lastUsedAt)}`],
				s.current ? pill("this one") : null,
				button("Sign out", {
					class: "btn danger",
					onclick: guard(async () => {
						await api("DELETE", `/v1/sessions/${encodeURIComponent(s.id)}`);
						if (s.current) signedOut();
						else await render();
						coco.toast(s.current ? "Signed out." : `${s.clientName} is signed out.`);
					}),
				}),
			),
		),
	);
}

async function keysSection() {
	const isOwner = me.user.kind === "owner";
	const [{ keys }, users] = await Promise.all([api("GET", "/v1/keys"), isOwner ? api("GET", "/v1/users").then((r) => r.users) : [me.user]]);
	const nameOf = new Map(users.map((u) => [u.id, u.username]));
	const owner = (k) => nameOf.get(k.userId) ?? `#${k.userId}`;
	const rows = keys.map((k) =>
		item(
			k.name,
			[isOwner ? `For ${owner(k)}` : null, `Created ${when(k.createdAt)}`, k.lastUsedAt ? `Last used ${when(k.lastUsedAt)}` : "Never used"].filter(Boolean),
			k.revokedAt
				? pill(`revoked ${when(k.revokedAt)}`)
				: button("Revoke", {
						class: "btn danger",
						onclick: guard(async () => {
							if (!(await coco.confirm(`Revoke the key ${k.name}? Whatever uses it stops working at once.`, "Revoke"))) return;
							await api("DELETE", `/v1/keys/${k.id}`);
							await render();
						}),
					}),
		),
	);
	const form = h(
		"form",
		{
			class: "stack",
			onsubmit: guard(async (ev) => {
				const f = ev.target;
				const body = { name: field(f, "name") };
				if (isOwner) body.userId = Number(field(f, "userId"));
				const k = await api("POST", "/v1/keys", body);
				await render(once(`The new key ${body.name} for ${owner(k)}. It is not shown again.`, k.key));
			}),
		},
		h(
			"div",
			{ class: "form-row" },
			labelled("Name", input("name", { maxlength: 60 })),
			isOwner
				? labelled(
						"For",
						h(
							"select",
							{ class: "input", name: "userId" },
							users.filter((u) => !u.disabled).map((u) => h("option", { value: u.id, selected: u.id === me.user.id }, `${u.username} (${u.kind})`)),
						),
					)
				: null,
			submit("Create key", "btn secondary"),
		),
	);
	return [
		card(
			isOwner ? "Everyone's keys" : "Your keys",
			h("p", { class: "muted" }, "A key acts as its user, for scripts and agents. Send it as Authorization: Bearer ck_…"),
			rows,
		),
		card("New key", form),
	];
}

async function usersSection() {
	const { users } = await api("GET", "/v1/users");
	const allApps = users.find((u) => u.kind === "owner")?.apps ?? [];
	const appChecks = (selected) =>
		h("div", { class: "actions apps" }, allApps.map((a) => h("label", { class: "check" }, h("input", { type: "checkbox", value: a, checked: selected.includes(a) }), a)));
	const checked = (checks) => [...checks.querySelectorAll("input:checked")].map((i) => i.value);
	const rows = users.flatMap((u) => {
		const twoStep = `Two-step verification ${u.mfa ? "on" : "off"}`;
		if (u.kind === "owner") return item(u.username, ["Every app", twoStep], pill("owner"));
		const apps = appChecks(u.apps);
		return [
			item(u.username, u.kind === "member" ? [twoStep] : [], u.disabled ? pill("disabled") : null, pill(u.kind)),
			h(
				"div",
				{ class: "stack" },
				apps,
				h(
					"div",
					{ class: "actions" },
					button("Save apps", {
						onclick: guard(async () => {
							await api("PATCH", `/v1/users/${u.id}`, { apps: checked(apps) });
							await render();
							coco.toast(`Apps saved for ${u.username}.`);
						}),
					}),
					u.kind === "member"
						? button("Set password", {
								onclick: guard(async () => {
									const data = await coco.dialog({
										title: `New password for ${u.username}`,
										body: [h("p", {}, "Their sessions are signed out."), labelled("Password (12+ characters)", password("password", "new-password", { minlength: 12 }))],
										action: "Set password",
									});
									if (!data) return;
									await api("PATCH", `/v1/users/${u.id}`, { password: data.get("password") });
									coco.toast(`Password set for ${u.username}.`);
								}),
							})
						: null,
					button(u.disabled ? "Enable" : "Disable", {
						class: u.disabled ? "btn" : "btn danger",
						onclick: guard(async () => {
							if (!u.disabled && !(await coco.confirm(`Disable ${u.username}? Their sessions and API keys are revoked.`, "Disable"))) return;
							await api("PATCH", `/v1/users/${u.id}`, { disabled: !u.disabled });
							await render();
						}),
					}),
				),
			),
		];
	});
	const createApps = appChecks([]);
	const form = h(
		"form",
		{
			class: "stack",
			onsubmit: guard(async (ev) => {
				const f = ev.target;
				const body = { username: field(f, "username"), kind: field(f, "kind"), apps: checked(createApps) };
				const pw = field(f, "password");
				if (pw) body.password = pw;
				const r = await api("POST", "/v1/users", body);
				await render(r.password ? once(`Password for ${r.user.username}. Share it safely; it is not shown again.`, r.password) : null);
				if (!r.password) coco.toast(`Created ${r.user.username}.`);
			}),
		},
		h(
			"div",
			{ class: "form-row" },
			labelled("Username", input("username", { pattern: USERNAME, autocapitalize: "none", autocomplete: "off" })),
			labelled("Kind", h("select", { class: "input", name: "kind" }, h("option", { value: "member" }, "member (person)"), h("option", { value: "agent" }, "agent (API keys only)"))),
			labelled("Password (members; empty = generate)", password("password", "new-password", { required: false })),
		),
		h("div", { class: "field" }, h("span", {}, "Apps"), createApps),
		h("div", { class: "actions" }, submit("Create user", "btn secondary")),
	);
	return [card(null, rows), card("New user", form)];
}

const setupToken = new URLSearchParams(location.hash.slice(1)).get("setup");
if (setupToken) renderSetup(setupToken);
else renderLogin();
