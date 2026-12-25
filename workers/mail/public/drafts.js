// What is being written, kept on the server as it is typed. This browser has its own copy of whatever the server doesn't
// have yet, so nothing is lost when the connection or the page goes; a mail sent without a connection waits in it.
import { api, ApiError } from "./api.js";
import { loadViews } from "./nav.js";
import { renderList } from "./list.js";
import { st } from "./state.js";

const LOCAL = "mail-draft:";
const path = (id, more = "") => `/api/drafts/${id}${more}`;
/** The server can't be reached, as opposed to: it said no. */
export const isOffline = (e) => !(e instanceof ApiError);

const local = {
	/** { id, rev, content, at, send: it was sent without a connection, asked: the server may know that already } */
	put: (d) => {
		try {
			localStorage.setItem(LOCAL + d.id, JSON.stringify(d));
		} catch {
			// full or switched off: the server's copy is the one that counts
		}
	},
	get: (id) => JSON.parse(localStorage.getItem(LOCAL + id) ?? "null"),
	drop: (id) => localStorage.removeItem(LOCAL + id),
	all: () => Object.keys(localStorage).filter((k) => k.startsWith(LOCAL)).map((k) => JSON.parse(localStorage.getItem(k))),
};
export const forgetLocalDrafts = () => local.all().forEach((d) => local.drop(d.id));

/** The drafts of the list on screen: every one, or those of the account that is open. */
export const draftsHere = () => (st.q ? [] : st.tier === "DRAFT" ? st.drafts : !st.tier && !st.nat && st.label === "DRAFT" ? st.drafts.filter((d) => d.account === st.account) : []);

export async function loadDrafts() {
	const known = new Map(st.drafts.map((d) => [d.id, d]));
	let items = st.drafts;
	try {
		({ items } = await api("/api/drafts"));
	} catch {
		// the last ones stay
	}
	// This browser's version of a draft is newer than the server's for as long as it has one.
	const mine = local.all().map((l) => ({ ...l.content, id: l.id, rev: l.rev, state: l.send ? "waiting" : "draft", updatedAt: l.at, error: null }));
	st.drafts = [...mine, ...items.filter((d) => d.state !== "waiting" && !mine.some((l) => l.id === d.id))].sort((a, b) => b.updatedAt - a.updatedAt);
	renderList();
	const unsent = items.find((d) => d.error && known.has(d.id) && known.get(d.id).error !== d.error);
	if (unsent) coco.toast(`“${unsent.subject || "(no subject)"}” wasn't sent: ${unsent.error} It is in your drafts.`, { error: true });
}

/** One draft on its way to the server: changes are saved one after the other, the newest version of them. */
export class DraftSaver {
	constructor({ id = crypto.randomUUID(), rev = 0 } = {}) {
		Object.assign(this, { id, rev, work: Promise.resolve(), uploaded: new Set() });
	}

	/** Kept here at once; the server gets it a moment after the typing stops. */
	changed(content, onState) {
		this.content = content;
		local.put({ id: this.id, rev: this.rev, content, at: Date.now() });
		clearTimeout(this.timer);
		this.timer = setTimeout(() => this.save(content).then(() => onState("Saved"), (e) => onState(isOffline(e) ? "No connection. Saved in this browser." : e.message)), 800);
	}

	/** Saves this version, after what is being saved already. */
	save(content) {
		clearTimeout(this.timer);
		return (this.work = this.work.catch(() => {}).then(async () => {
			const missing = () => (this.files ?? []).filter((f) => f.blob && !this.uploaded.has(f.id));
			// The server takes files for a draft it knows, and lists them once it has them.
			do {
				if (!this.rev && missing().length) await this.put({ ...content, files: content.files.filter((f) => !missing().some((x) => x.id === f.id)) });
				for (const f of missing()) {
					try {
						await api(path(this.id, `/files/${f.id}`), { method: "PUT", blob: f.blob });
						this.uploaded.add(f.id);
					} catch (e) {
						if (e.code !== "conflict") throw e;
						this.fork(content);
						break;
					}
				}
				if (!missing().length) await this.put(content);
			} while (missing().length); // it became a new draft meanwhile, which needs the files too
			const l = local.get(this.id);
			if (l && !l.send && JSON.stringify(l.content) === JSON.stringify(content)) local.drop(this.id);
		}));
	}

	/** Changed, sent or discarded on another device: what was written here goes on as a draft of its own. */
	fork(content) {
		this.copyOf = this.id;
		local.drop(this.id);
		Object.assign(this, { id: crypto.randomUUID(), rev: 0, unsure: null });
		this.uploaded.clear();
		local.put({ id: this.id, rev: 0, content, at: Date.now() });
	}

	async put(content) {
		// The last one may have arrived without its answer coming back. Said again first, it isn't taken for someone else's change.
		const unsure = this.unsure;
		this.unsure = null;
		if (unsure && JSON.stringify(unsure) !== JSON.stringify(content)) await this.put(unsure);
		try {
			this.rev = (await api(path(this.id), { method: "PUT", json: { ...content, rev: this.rev, copyOf: this.copyOf } })).rev;
		} catch (e) {
			if (isOffline(e)) this.unsure = content;
			if (e.code !== "conflict") throw e;
			this.fork(content);
			await this.put(content);
		}
	}

	async send(content) {
		this.asked = false;
		await this.save(content);
		this.asked = true; // from here on it may be on its way, even when no answer comes back
		await api(path(this.id, "/send"), { method: "POST" });
	}

	/** It goes once the connection is back. */
	sendLater(content) {
		clearTimeout(this.timer);
		local.put({ id: this.id, rev: this.rev, content, send: true, asked: this.asked, at: Date.now() });
		loadDrafts();
	}

	/** Back to being written, also when it was waiting for a connection. */
	async cancel() {
		const waiting = local.get(this.id);
		if (waiting?.send && !waiting.asked) {
			local.put({ ...waiting, send: false });
			return { ...waiting.content, id: this.id, rev: this.rev };
		}
		const back = await api(path(this.id, "/cancel"), { method: "POST" });
		local.drop(this.id);
		return back;
	}

	discard() {
		clearTimeout(this.timer);
		local.drop(this.id);
		return (this.work = this.work.catch(() => {}).then(() => (this.rev ? api(path(this.id), { method: "DELETE" }) : null)));
	}
}

let flushing = false;
/** Brings the server what it missed while there was no connection. `open`: the draft being written, which sees to itself. */
export async function flushDrafts(open) {
	if (flushing) return;
	flushing = true;
	try {
		for (const l of local.all()) {
			if (l.id === open) continue;
			const saver = new DraftSaver(l);
			try {
				if (l.asked) await api(path(l.id, "/send"), { method: "POST" });
				else if (l.send) await saver.send(l.content);
				else await saver.save(l.content);
				if (l.send) local.drop(saver.id);
			} catch (e) {
				if (isOffline(e) || e.status >= 500) return;
				if (!l.send) continue;
				local.drop(l.id);
				// Saved but not sent, it is a draft on the server. Otherwise this browser goes on keeping it.
				if (!saver.asked && !l.asked) local.put({ ...l, id: saver.id, rev: saver.rev, send: false });
				coco.toast(`“${l.content.subject || "(no subject)"}” wasn't sent: ${e.message}`, { error: true });
			}
		}
	} finally {
		flushing = false;
		await Promise.all([loadDrafts(), loadViews()]);
	}
}
