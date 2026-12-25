// The suite's page helpers (/coco.js) as this app uses them, and the API. Text from events only ever becomes text nodes.
export const { h, icon, confirm, toast } = coco;

export const iconButton = (name, label, onclick) => h("button", { type: "button", class: "icon-btn", title: label, "aria-label": label, onclick }, icon(name));

/** A control with its name above it. */
export const field = (label, control) => h("label", { class: "field" }, h("span", {}, label), control);

/** A call of /api/v1 with the sign-in cookies. A 401 is tried once more: a parallel request may just have renewed them. */
export async function api(path, method = "GET", body, again = true) {
	const res = await fetch(`/api/v1${path}`, {
		method,
		headers: body === undefined ? {} : { "content-type": "application/json" },
		body: body === undefined ? undefined : JSON.stringify(body),
	});
	if (res.status === 401) {
		if (again) return api(path, method, body, false);
		location.href = "/login";
	}
	const data = await res.json().catch(() => ({}));
	if (!res.ok) throw new Error(data.message || data.error || `The server said ${res.status}`);
	return data;
}

/** Runs an action and shows why it failed. */
export const run = async (action) => {
	try {
		return await action();
	} catch (err) {
		toast(err.message, { error: true });
		return undefined;
	}
};

/** A window over the page with its buttons at the bottom, always in sight. */
export const dialog = (title, body, { actions = [], cls } = {}) =>
	coco.modal({ title, cls, body: [h("div", { class: "stack" }, body), actions.length ? h("footer", { class: "actions end" }, actions) : ""] });

/** Asks which of `choices` ([label, value]); undefined when the dialog is closed. */
export function ask(title, text, choices) {
	return new Promise((resolve) => {
		let answer;
		const el = dialog(title, h("p", {}, text), {
			cls: "ask",
			actions: choices.map(([label, value]) => h("button", { type: "button", class: "btn", onclick: () => ((answer = value), el.close()) }, label)),
		});
		el.addEventListener("close", () => resolve(answer));
	});
}

/** Text with its http(s) addresses as links. */
export function linked(text) {
	return text.split(/(https?:\/\/[^\s<>"]+)/g).map((part, i) => (i % 2 ? link(part, part) : part));
}

/** A link for an http(s) address; anything else stays text. */
export function link(url, label) {
	let ok = false;
	try {
		ok = ["http:", "https:"].includes(new URL(url).protocol);
	} catch {
		ok = false;
	}
	return ok ? h("a", { href: url, target: "_blank", rel: "noopener noreferrer" }, label) : label;
}
