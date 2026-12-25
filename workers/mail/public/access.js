// Who else gets at the mail: agents' API keys and people, each with their own permissions and accounts.
import { api, attempt } from "./api.js";
import { fullDate } from "./dates.js";
import { errorLine, spinner } from "./shell.js";
import { accountById, st } from "./state.js";

const { h, icon } = coco;

const PERMS = [["read", "Read mail"], ["seen", "Mark seen/unseen"], ["organize", "Organize (star, archive, trash, tiers)"], ["send", "Send mail"], ["connect", "Connect new accounts"]];
const permName = (id) => PERMS.find((p) => p[0] === id)?.[1] ?? id;
const accountNames = (ids) => (ids ? ids.map((id) => accountById(id)?.email ?? `#${id}`).join(", ") : "all accounts");
const pill = (text) => h("span", { class: "pill" }, text);

/** Something that can't be looked up again, shown in a window with a button that copies it. */
function secret(title, rows) {
	coco.modal({
		title,
		body: h(
			"div",
			{ class: "stack" },
			h("p", {}, "Copy it now: it is shown only once."),
			rows.map(([label, value]) =>
				h(
					"div",
					{ class: "field" },
					h("span", {}, label),
					h("code", { class: "secret" }, value),
					h("button", { type: "button", class: "btn", onclick: () => attempt(async () => { await navigator.clipboard.writeText(value); coco.toast("Copied"); }) }, icon("copy"), "Copy"),
				),
			),
		),
	});
}

/** The part of a form that says what a key or a person may do. */
function grantFields(allAccounts, perspectives) {
	const check = (name, value, label, checked) => h("label", { class: "check" }, h("input", { type: "checkbox", name, value, checked }), h("span", {}, label));
	const accounts = h("div", { class: "stack", hidden: allAccounts }, st.accounts.map((a) => check("account", a.id, a.email, false)));
	const all = check("all", "1", "All accounts", allAccounts);
	all.onchange = () => (accounts.hidden = all.querySelector("input").checked);
	return [
		h("fieldset", {}, h("legend", {}, "May"), PERMS.map(([k, name]) => check("scope", k, name, k === "read" || k === "seen"))),
		h("fieldset", {}, h("legend", {}, "In"), all, accounts),
		h("label", { class: "field" }, h("span", {}, "Unread"), h("select", { class: "input", name: "perspective" }, perspectives.map(([value, name]) => h("option", { value }, name)))),
	];
}

const readGrant = (data) => ({
	scopes: data.getAll("scope"),
	perspective: data.get("perspective"),
	accounts: data.get("all") ? null : data.getAll("account").map(Number),
});

/** A card whose list is loaded after it is on screen, with a form that makes another one under it. */
function accessCard({ title, lead, load, item, none, form }) {
	const list = h("div", {}, spinner());
	const reload = async () => {
		try {
			const items = await load();
			list.replaceChildren(...(items.length ? items.map((x) => item(x, reload)) : [h("p", { class: "muted" }, none)]));
		} catch (e) {
			list.replaceChildren(h("div", { class: "stack" }, errorLine(e.message)));
		}
	};
	reload();
	const { label, name, fields, submit, create } = form;
	const problem = h("div", {});
	const make = h(
		"form",
		{
			class: "stack",
			onsubmit: async (e) => {
				e.preventDefault();
				problem.replaceChildren();
				try {
					const made = await create(new FormData(make));
					make.reset();
					details.open = false;
					secret(...made);
					reload();
				} catch (error) {
					problem.replaceChildren(errorLine(error.message));
				}
			},
		},
		h("label", { class: "field" }, h("span", {}, name), h("input", { class: "input", name: "name", required: true, maxlength: 60, autocapitalize: "none" })),
		fields,
		problem,
		h("button", { class: "btn primary" }, submit),
	);
	const details = h("details", { class: "new" }, h("summary", { class: "btn secondary" }, icon("plus"), label), make);
	return h("section", { class: "card" }, h("h2", {}, title), h("p", { class: "muted small" }, lead), list, h("div", { class: "stack divided" }, details));
}

const grantFacts = (g) => [h("div", { class: "muted" }, g.scopes.map(permName).join(", ")), h("div", { class: "muted wrap" }, `In ${accountNames(g.accounts)}`)];

export const keysCard = () =>
	accessCard({
		title: "Agents and API keys",
		lead: "Each key has its own permissions and its own unread.",
		load: () => api("/api/keys"),
		none: "No keys yet.",
		item: (k, reload) =>
			h(
				"div",
				{ class: "item" },
				h(
					"div",
					{ class: "item-main" },
					h("b", { class: "wrap" }, k.name),
					" ",
					pill(k.perspective === "agent" ? "agent" : "acts as me"),
					k.revoked_at ? [" ", pill("revoked")] : null,
					grantFacts(k),
					h("div", { class: "muted" }, k.last_used ? `Last used ${fullDate(new Date(k.last_used).getTime())}` : "Never used"),
				),
				k.revoked_at
					? null
					: h(
							"button",
							{
								type: "button",
								class: "btn danger",
								onclick: async () => {
									if (!(await coco.confirm(`Revoke "${k.name}"? Anything using it stops working immediately.`, "Revoke"))) return;
									attempt(async () => {
										await api(`/api/keys/${k.id}`, { method: "DELETE" });
										await reload();
									});
								},
							},
							"Revoke",
						),
			),
		form: {
			label: "New key",
			name: "Name, for example triage-agent",
			fields: grantFields(true, [["agent", "Agent: has its own unread, can't change my read state"], ["human", "Acts as me: shares my real read state"]]),
			submit: "Create key",
			create: async (data) => {
				const r = await api("/api/keys", { method: "POST", json: { name: data.get("name"), ...readGrant(data) } });
				return ["New key", [["Key", r.key]]];
			},
		},
	});

export const peopleCard = () =>
	accessCard({
		title: "People",
		lead: "A Coco account (the same sign-in as the other Coco apps) with limited access to mail.",
		load: () => api("/api/members"),
		none: "Nobody yet.",
		item: (m, reload) =>
			h(
				"div",
				{ class: "item" },
				h("div", { class: "item-main" }, h("b", { class: "wrap" }, m.username), " ", pill(m.perspective === "agent" ? "own unread" : "shares my read state"), m.disabled ? [" ", pill("disabled")] : null, grantFacts(m)),
				m.disabled
					? null
					: h(
							"div",
							{ class: "actions" },
							h(
								"button",
								{
									type: "button",
									class: "btn",
									onclick: async () => {
										if (!(await coco.dialog({ title: `New password for ${m.username}?`, body: [h("p", {}, "The old one stops working and they are signed out.")], action: "New password" }))) return;
										attempt(async () => {
											const r = await api(`/api/members/${m.id}/password`, { method: "POST" });
											secret("New password", [["Username", m.username], ["Password", r.password]]);
										});
									},
								},
								"New password",
							),
							h(
								"button",
								{
									type: "button",
									class: "btn danger",
									onclick: async () => {
										if (!(await coco.confirm(`Disable ${m.username}? Their Coco account is turned off (in every Coco app) and they are signed out immediately.`, "Disable"))) return;
										attempt(async () => {
											await api(`/api/members/${m.id}`, { method: "DELETE" });
											await reload();
										});
									},
								},
								"Disable",
							),
						),
			),
		form: {
			label: "New person",
			name: "Username (a strong password is generated)",
			fields: grantFields(false, [["agent", "Own unread: doesn't touch my read state"], ["human", "Shares my real read state"]]),
			submit: "Create login",
			create: async (data) => {
				const r = await api("/api/members", { method: "POST", json: { username: data.get("name"), ...readGrant(data) } });
				return ["New login", [["Username", r.username], ["Password", r.password]]];
			},
		},
	});
