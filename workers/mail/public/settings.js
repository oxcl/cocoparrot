// Settings, as cards: accounts and their tiers, new ones, addresses of own domains, agents' keys, people, translation.
import { translationSettings } from "/translate/translate.js";
import { keysCard, peopleCard } from "./access.js";
import { api, attempt } from "./api.js";
import { connectButtons, reconnect } from "./connect.js";
import { forgetLocalDrafts } from "./drafts.js";
import { loadList, markOpen } from "./list.js";
import { loadAccounts, showAccount } from "./nav.js";
import { showBlank, trPrefs } from "./reader.js";
import { emptyState, errorLine, goBack, iconButton, showList, showPage, spinner, ui } from "./shell.js";
import { accountById, isOwner, st } from "./state.js";

const { h, icon } = coco;

const PROVIDERS = { google: "Google", microsoft: "Microsoft", proton: "Proton", imap: "IMAP", domain: "Your domain" };
export const card = (title, ...children) => h("section", { class: "card" }, h("h2", {}, title), children);

export function closeSettings() {
	goBack(() => {});
	showList();
}

export async function signOut() {
	await fetch("/auth/logout", { method: "POST", headers: { "Content-Type": "application/json" } });
	forgetLocalDrafts();
	location.href = "/login.html";
}

const tierOptions = (chosen) => st.tiers.map((t) => h("option", { value: t.id, selected: t.id === chosen }, t.name));

function accountItem(a) {
	const tier = h(
		"select",
		{
			class: "input",
			"aria-label": `Tier of ${a.email}`,
			onchange: () =>
				attempt(async () => {
					await api(`/api/accounts/${a.id}/tier`, { method: "POST", json: { tier: tier.value } });
					await loadAccounts();
					loadList(false);
					coco.toast("Saved");
				}),
		},
		tierOptions(a.tier),
	);
	const remove = async () => {
		if (!(await coco.confirm(`Remove ${a.email} from Coco Mail? Its synced mail is deleted here and access to it is revoked. The mailbox itself is untouched.`, "Remove"))) return;
		await attempt(async () => {
			await api(`/api/accounts/${a.id}`, { method: "DELETE" });
			if (st.account === a.id) st.account = null;
			await loadAccounts();
			await loadList();
			openSettings();
		});
	};
	return h(
		"div",
		{ class: "item" },
		h(
			"div",
			{ class: "item-main" },
			h("b", { class: "wrap" }, a.email),
			h("div", { class: "muted" }, PROVIDERS[a.provider] ?? a.provider),
			a.status === "ok" ? null : h("div", { class: "error small" }, a.status === "needs_reconnect" ? "Sign-in expired or revoked" : a.status),
		),
		h(
			"div",
			{ class: "actions" },
			a.status === "ok" ? null : h("button", { type: "button", class: "btn primary", onclick: () => reconnect(a) }, "Reconnect"),
			tier,
			h("button", { type: "button", class: "btn", onclick: () => showAccount(a.id) }, "Open inbox"),
			a.provider === "domain" ? h("button", { type: "button", class: "btn", onclick: () => showAliases(a.id) }, "Addresses") : null,
			iconButton("trash", `Remove ${a.email}`, { onclick: remove }),
		),
	);
}

/** The addresses of an own domain: one inbox, many addresses. A card under the accounts. */
async function showAliases(id) {
	const box = h("section", { class: "card", id: "aliases" });
	ui.page.querySelector("#aliases")?.remove();
	ui.page.querySelector("#accounts").after(box);
	const base = `/api/accounts/${id}/aliases`;
	const change = (address, json) =>
		attempt(async () => {
			await api(`${base}/${encodeURIComponent(address)}`, { method: "PATCH", json });
			await draw();
		});
	const draw = async () => {
		let d;
		try {
			d = await api(base);
		} catch (e) {
			box.replaceChildren(h("h2", {}, "Addresses"), h("div", { class: "stack" }, errorLine(e.message)));
			return;
		}
		const local = h("input", { class: "input", "aria-label": "New address before the @", placeholder: "new-alias", autocapitalize: "none", required: true });
		box.replaceChildren(
			h("h2", {}, `Addresses @${d.domain}`),
			h("p", { class: "muted small" }, "One inbox, many addresses."),
			h(
				"form",
				{
					class: "item",
					onsubmit: (e) => {
						e.preventDefault();
						attempt(async () => {
							await api(base, { method: "POST", json: { local: local.value } });
							await draw();
						});
					},
				},
				local,
				h("span", { class: "wrap" }, `@${d.domain}`),
				h("button", { class: "btn secondary" }, "Create"),
			),
			...d.aliases.map((a) => {
				const tier = h("select", { class: "input", "aria-label": `Tier of ${a.address}`, onchange: () => change(a.address, { tier: tier.value || null }) }, h("option", { value: "" }, "The domain's tier"), tierOptions(a.tier));
				return h(
					"div",
					{ class: "item" },
					h("div", { class: "item-main" }, h("b", { class: "wrap" }, a.address.split("@")[0]), h("div", { class: "muted" }, [`${a.count} mail${a.count === 1 ? "" : "s"}`, a.unread ? `${a.unread} unread` : "", a.enabled ? "" : "disabled"].filter(Boolean).join(", "))),
					h("div", { class: "actions" }, tier, h("button", { type: "button", class: a.enabled ? "btn danger" : "btn", onclick: () => change(a.address, { enabled: !a.enabled }) }, a.enabled ? "Disable" : "Enable")),
				);
			}),
			d.aliases.length ? "" : emptyState("No addresses yet. Any address that receives mail appears here."),
		);
	};
	box.replaceChildren(spinner());
	await draw();
	box.scrollIntoView({ block: "nearest" });
}

/** section: "translation" scrolls to it. Everyone has translation and Sign out; accounts, keys and people are the owner's. */
export function openSettings(section) {
	st.sel = null; // a message still loading stays out of the way
	st.picked.clear();
	showBlank();
	markOpen(null);
	const translation = h("section", { class: "card", id: "translation" }, h("div", { class: "stack" }, translationSettings(trPrefs, { what: "mail" })));
	ui.page.replaceChildren(
		h("div", { class: "page-title" }, iconButton("back", "Back to the list", { "data-close": true, onclick: closeSettings }), h("h1", {}, "Settings")),
		...(isOwner()
			? [
					h("section", { class: "card", id: "accounts" }, h("h2", {}, "Accounts"), h("p", { class: "muted small" }, "The tier decides where an address's mail lands."), st.accounts.map(accountItem)),
					card("Add an account", h("div", { class: "stack" }, h("div", { class: "actions" }, connectButtons()))),
					keysCard(),
					peopleCard(),
				]
			: []),
		translation,
		card(
			"Sign out",
			h("p", { class: "muted" }, `Signed in as ${st.me.name}. Your password, two-step verification and sessions are in the Coco Auth console.`),
			h("div", { class: "stack" }, h("div", { class: "actions" }, h("button", { type: "button", class: "btn", onclick: () => attempt(signOut) }, icon("signout"), "Sign out"))),
		),
	);
	showPage();
	ui.page.scrollTop = 0;
	if (section) ui.page.querySelector(`#${section}`).scrollIntoView();
}
