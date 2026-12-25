// @ts-check
// Chrome-style translation for a product's web page, the twin of android/core/ai (docs/ai/API.md "On the web").
// A plain ES module without dependencies: a product serves it with translate.css, and draws
//   const t = new DocumentTranslation({ client, prefs, contact: "mail:<address>" });
//   page.prepend(translateBar(t, { what: "mail", contact: "Anna", onSettings }), translatingPill(t));
//   t.subscribe(() => …draw t.answer, or the original while it is null…);
//   t.open({ subject, html, text });
// Translated text is untrusted: put it on the page with textContent, or its html in a sandboxed, script-free iframe.

// ---- language detection: the same rules as Kotlin's LanguageDetector, both tested against fixtures/languages.json ----

/** [script, first UTF-16 unit, last]. Letters outside these count as another script. @type {[string, number, number][]} */
const SCRIPTS = [
	["Latin", 0x0041, 0x024f],
	["Greek", 0x0370, 0x03ff],
	["Cyrillic", 0x0400, 0x052f],
	["Armenian", 0x0530, 0x058f],
	["Hebrew", 0x0590, 0x05ff],
	["Arabic", 0x0600, 0x06ff],
	["Arabic", 0x0750, 0x077f],
	["Arabic", 0xfb50, 0xfdff],
	["Arabic", 0xfe70, 0xfeff],
	["Devanagari", 0x0900, 0x097f],
	["Thai", 0x0e00, 0x0e7f],
	["Georgian", 0x10a0, 0x10ff],
	["Hangul", 0x1100, 0x11ff],
	["Hangul", 0xac00, 0xd7af],
	["Kana", 0x3040, 0x30ff],
	["Han", 0x4e00, 0x9fff],
];
/** Scripts that mean one language. @type {Record<string, string>} */
const SCRIPT_LANGUAGE = { Greek: "el", Armenian: "hy", Hebrew: "he", Devanagari: "hi", Thai: "th", Georgian: "ka", Hangul: "ko", Kana: "ja" };
/** Common words that tell Latin-script languages apart. */
const STOPWORDS = Object.entries({
	en: "the and you that this with for are have not your will from what hello thanks please is it to of in",
	es: "el la los las que de y en un una por con para es no hola gracias pero como mañana",
	fr: "le la les des et est un une que pour pas vous nous dans bonjour merci avec je demain",
	de: "der die das und ist nicht ich du sie mit für ein eine auf hallo danke morgen wir",
	it: "il lo gli che di e un una per non con sono ciao grazie domani ma come del",
	pt: "o os as que de e um uma para não com você olá obrigado amanhã mas como do da",
	tr: "ve bir bu için ne ben sen merhaba teşekkürler yarın ama çok değil ile",
	pl: "i w nie na to jest się że z cześć dziękuję jutro ale jak do",
	nl: "de het een en van ik je niet dat is met hallo dank morgen maar voor",
}).map(([lang, words]) => /** @type {const} */ ([lang, new Set(words.split(" "))]));
const MIN_LETTERS = 4;

/** The language the letters of `text` are mostly in, or null if unsure. @param {string} text @returns {string | null} */
export const detect = (text) => scored(text)?.lang ?? null;

/**
 * The language most of the texts are in, weighted by their letters, or null when none holds a clear majority. Texts in a
 * language this can't tell count too: as `others`, what the server saw in them, or against every language without it.
 * @param {string[]} texts @param {string | null} [others]
 * @returns {string | null}
 */
export function dominant(texts, others = null) {
	/** @type {Map<string, number>} */
	const weights = new Map();
	let total = 0;
	for (const s of texts.map(scored)) {
		if (!s) continue;
		total += s.letters;
		const lang = s.lang ?? others;
		if (lang) weights.set(lang, (weights.get(lang) ?? 0) + s.letters);
	}
	for (const [lang, weight] of weights) if (weight * 2 > total) return lang;
	return null;
}

/** `lang` null: undecided; null: too few letters to be a language. @param {string} text @returns {{ lang: string | null, letters: number } | null} */
function scored(text) {
	const clean = text.replace(/https?:\/\/\S+|www\.\S+/g, " ");
	const letters = clean.match(/\p{L}/gu)?.filter((c) => c.length === 1) ?? [];
	if (letters.length < MIN_LETTERS) return null;
	/** @type {Record<string, number>} */
	const counts = {};
	for (const c of letters) {
		const code = c.charCodeAt(0);
		const script = SCRIPTS.find(([, from, to]) => code >= from && code <= to)?.[0] ?? "Other";
		counts[script] = (counts[script] ?? 0) + 1;
	}
	const [script, n] = Object.entries(counts).reduce((a, b) => (b[1] > a[1] ? b : a));
	if (n * 10 < letters.length * 6) return { lang: null, letters: letters.length };
	const lang =
		script === "Latin" ? latin(clean)
		: script === "Arabic" ? (/[پچژگکی]/.test(clean) ? "fa" : "ar")
		: script === "Cyrillic" ? (/[іїєґІЇЄҐ]/.test(clean) ? "uk" : "ru")
		: script === "Han" ? (counts.Kana ? "ja" : "zh")
		: (SCRIPT_LANGUAGE[script] ?? null);
	return { lang, letters: n };
}

/** @param {string} text @returns {string | null} */
function latin(text) {
	const words = text.toLowerCase().match(/\p{L}+/gu) ?? [];
	if (words.length < 3) return null;
	const [best, second] = STOPWORDS.map(([lang, set]) => ({ lang, hits: words.filter((w) => set.has(w)).length })).sort((a, b) => b.hits - a.hits);
	// Two clear hits, and a lead over the runner-up (es/pt/it share words).
	return best.hits >= 2 && best.hits > second.hits ? best.lang : null;
}

/** "Armenian" for "hy": the English name, or the code itself when the browser doesn't know it. @param {string} code */
export function languageName(code) {
	try {
		return new Intl.DisplayNames(["en"], { type: "language" }).of(code) ?? code;
	} catch {
		return code;
	}
}

/** The language of this browser's interface: where translations go unless settings say otherwise. */
export const deviceLanguage = () => (globalThis.navigator?.language || "en").split("-")[0].toLowerCase();

/** The ones the target picker offers (the browser's own is always added). */
const COMMON_LANGUAGES = ["en", "hy", "fa", "ru", "ar", "de", "fr", "es", "it", "pt", "tr", "uk", "pl", "nl", "he", "el", "ka", "hi", "zh", "ja", "ko"];

// ---- documents ----

/** What a mail (or page) says; `html` wins over `text`. @typedef {{ subject?: string | null, html?: string | null, text?: string | null }} Doc */
/** The server's answer (docs/ai/API.md). @typedef {{ target: string, from: string, subject?: string, html?: string, text?: string, truncated: boolean }} DocAnswer */

/** Enough letters to know a language by; long mails are not read to their end for it. */
const DETECT_CHARS = 20_000;
/** As much of it goes to the server when the page can't tell. */
const SAMPLE_CHARS = 1_000;

/** What tells the language of a document: what its writer wrote if that says anything, else with the quoted mails below it. @param {Doc} doc */
function documentWords(doc) {
	const words = (/** @type {boolean} */ quotes) => [doc.subject ?? "", readableText(doc, quotes).slice(0, DETECT_CHARS)];
	const own = words(false);
	return own.some(scored) ? own : words(true);
}

/** The language of a document as far as this page can tell; `TranslateClient.language` asks the server. @param {Doc} doc */
export const documentLanguage = (doc) => dominant(documentWords(doc));

/** The text a reader sees. Parsing here runs and loads nothing. @param {Doc} doc @param {boolean} quotes with quoted mails */
function readableText({ html, text }, quotes) {
	// Without quotes, "On … Anna wrote:" above one goes as well.
	if (!html) return quotes ? (text ?? "") : (text ?? "").replace(/^.*:[ \t]*\r?\n(?:[ \t]*\r?\n)*(?=>)/gm, "").replace(/^>.*$/gm, "");
	const { body } = new DOMParser().parseFromString(html, "text/html");
	const skip = "style,script,title,code,kbd,samp,[hidden],[style*='display:none' i],[style*='display: none' i]" + (quotes ? "" : ",blockquote,.gmail_quote");
	for (const e of body.querySelectorAll(skip)) e.remove();
	for (const e of body.querySelectorAll("br,p,div,td,li,tr,h1,h2,h3,h4,h5,h6")) e.after(" ");
	return body.textContent ?? "";
}

/** Server error codes as something to read; anything else is shown as the server said it. @type {Record<string, string>} */
const ERRORS = {
	ai_unavailable: "the translator isn't answering right now, or its usage limit is reached.",
};

/** Why it failed, to read after "Couldn't translate: ". @param {unknown} e */
function problem(e) {
	const message = e instanceof Error ? e.message : String(e);
	if (/^(Failed to fetch|NetworkError|Load failed)/.test(message)) return "you seem to be offline."; // Chrome, Firefox, Safari
	if (/^\s*</.test(message)) return "the server had a problem."; // an error page
	return ERRORS[message] ?? message;
}

/** Inline pictures (data: URLs) stay here: they can be megabytes, and the server only needs the words. In quotes their base64 may be folded over lines. */
const INLINE_IMAGE = /data:image\/[a-z]+;base64,(?:[a-z0-9+/=\s]+(?=["'])|[a-z0-9+/=]+)/gi;

/**
 * The product's document route, with the answers of this page kept in memory: a document shown again doesn't ask.
 * `post` sends the JSON body to the product's `POST …/translate/document` and gives the parsed answer or throws.
 */
export class TranslateClient {
	/** Per document object, by target language. @type {WeakMap<Doc, Map<string, DocAnswer>>} */
	#answers = new WeakMap();
	/** Questions on their way, likewise. @type {WeakMap<Doc, Map<string, Promise<DocAnswer>>>} */
	#asking = new WeakMap();
	/** The languages the server was asked for. @type {WeakMap<Doc, Promise<string | null>>} */
	#languages = new WeakMap();
	#post;

	/** @param {(body: object) => Promise<any>} post */
	constructor(post) {
		this.#post = post;
	}

	/** The answer this page already has. @param {Doc} doc @param {string} target */
	known(doc, target) {
		return this.#answers.get(doc)?.get(target) ?? null;
	}

	/**
	 * `fresh` asks the LLM again and replaces every saved answer. While an answer is on its way, asking again waits for
	 * that one: a second question would be paid for too.
	 * @param {Doc} doc @param {string} target @param {boolean} [fresh] @returns {Promise<DocAnswer>}
	 */
	translate(doc, target, fresh = false) {
		const asking = this.#asking.get(doc) ?? new Map();
		this.#asking.set(doc, asking);
		if (!asking.has(target)) asking.set(target, this.#ask(doc, target, fresh).finally(() => asking.delete(target)));
		return asking.get(target);
	}

	/**
	 * The language of a document this page can't tell, in whatever letters it is written: the server says it by
	 * translating the beginning. @param {Doc} doc @param {string} target @returns {Promise<string | null>}
	 */
	language(doc, target) {
		const asked = this.#languages.get(doc) ?? this.#identify(doc, target);
		this.#languages.set(doc, asked);
		asked.catch(() => this.#languages.delete(doc));
		return asked;
	}

	/** @param {Doc} doc @param {string} target */
	async #identify(doc, target) {
		const words = documentWords(doc);
		const undecided = words.filter((t) => scored(t)?.lang === null);
		if (!undecided.length) return dominant(words);
		const { from } = await this.#post({ target, text: undecided.join("\n\n").slice(0, SAMPLE_CHARS) });
		return dominant(words, from);
	}

	/** @param {Doc} doc @param {string} target @param {boolean} fresh @returns {Promise<DocAnswer>} */
	async #ask(doc, target, fresh) {
		/** @type {string[]} */
		const images = [];
		const html = doc.html?.replace(INLINE_IMAGE, (url) => `data:,coco-image-${images.push(url) - 1}`);
		const subject = doc.subject?.trim() ? doc.subject : undefined;
		const text = !html && doc.text?.trim() ? doc.text : undefined;
		const answer = await this.#post({ target, subject, ...(html ? { html } : text ? { text } : {}), ...(fresh ? { fresh } : {}) });
		if (!answer || (html && typeof answer.html !== "string") || (text && typeof answer.text !== "string")) throw new Error("the translation came back incomplete.");
		if (html) answer.html = answer.html.replace(/data:,coco-image-(\d+)/g, (/** @type {string} */ mark, /** @type {string} */ i) => images[+i] ?? mark);
		const byTarget = this.#answers.get(doc) ?? new Map();
		this.#answers.set(doc, byTarget.set(target, answer));
		return answer;
	}
}

// ---- settings and rules ----

/** A standing choice, like Chrome's "Always translate" and "Never translate" lists. None means: offer. @typedef {"Always" | "Never"} Rule */
/** `contacts` keys are the app's own ("mail:<address>"). @typedef {{ offer: boolean, target: string, languages: Record<string, Rule>, contacts: Record<string, Rule> }} Settings */

const STORAGE_KEY = "translation";

/**
 * What to do with text in `lang` from `contact`: nothing if it's already the target; else the contact's rule, then the
 * language's rule, then ask (if `offer`). `lang` null is unknown: only the contact's rule decides.
 * @param {Settings} s @param {string | null} lang @param {string | null} contact
 * @returns {"hidden" | "offer" | "auto"}
 */
export function decide(s, lang, contact) {
	if (lang === s.target) return "hidden";
	const rule = s.contacts[contact ?? ""] ?? s.languages[lang ?? ""];
	return rule === "Always" ? "auto" : rule === "Never" || !s.offer || !lang ? "hidden" : "offer";
}

/** Tells subscribers that something changed. */
class Observable {
	/** @type {Set<() => void>} */
	#listeners = new Set();

	/** Calls `listener` now and after every change. @param {() => void} listener */
	subscribe(listener) {
		this.#listeners.add(listener);
		listener();
	}

	changed() {
		for (const listener of this.#listeners) listener();
	}
}

/** How translation behaves in this browser, kept in its localStorage. */
export class TranslationPrefs extends Observable {
	#storage;

	/** @param {Pick<Storage, "getItem" | "setItem">} [storage] @param {string} [defaultTarget] */
	constructor(storage = localStorage, defaultTarget = deviceLanguage()) {
		super();
		this.#storage = storage;
		/** @type {Settings} */
		this.settings = { offer: true, target: defaultTarget, languages: {}, contacts: {} };
		this.#read();
		// Another tab changed them.
		globalThis.addEventListener?.("storage", (e) => {
			if (e.key !== STORAGE_KEY) return;
			this.#read();
			this.changed();
		});
	}

	/** Takes over what is stored, as far as it makes sense; for the rest, what is set now stays. */
	#read() {
		/** @type {any} */
		let saved;
		try {
			saved = JSON.parse(this.#storage.getItem(STORAGE_KEY) ?? "null");
		} catch {
			return;
		}
		if (typeof saved?.offer === "boolean") this.settings.offer = saved.offer;
		if (/^[a-z]{2,3}(-[a-z0-9]{2,8})*$/i.test(saved?.target) && typeof saved.target === "string") this.settings.target = saved.target;
		for (const kind of /** @type {const} */ (["languages", "contacts"])) {
			if (saved?.[kind]) this.settings[kind] = Object.fromEntries(Object.entries(saved[kind]).filter(([, rule]) => rule === "Always" || rule === "Never"));
		}
	}

	/** @param {Partial<Settings>} change */
	#set(change) {
		this.#read(); // another tab may have added a rule since
		Object.assign(this.settings, change);
		try {
			this.#storage.setItem(STORAGE_KEY, JSON.stringify(this.settings));
		} catch {
			// The browser keeps nothing (full, or private browsing): it holds until the page closes.
		}
		this.changed();
	}

	/** @param {boolean} offer */
	setOffer(offer) {
		this.#set({ offer });
	}

	/** @param {string} target */
	setTarget(target) {
		this.#set({ target });
	}

	/** `rule` null removes the rule (back to asking). @param {"languages" | "contacts"} kind @param {string} key @param {Rule | null} rule */
	setRule(kind, key, rule) {
		this.#read();
		const { [key]: _, ...rest } = this.settings[kind];
		this.#set({ [kind]: rule ? { ...rest, [key]: rule } : rest });
	}
}

// ---- the translation of one open document ----

/**
 * Where the translate bar of one document stands: `idle` (no bar), `offer`, `working`, `translated` or `failed`.
 * `answer` is what to show instead of the original, null for the original.
 */
export class DocumentTranslation extends Observable {
	/** @type {"idle" | "offer" | "working" | "translated" | "failed"} */
	phase = "idle";
	/** Translating right now, the first time or again: the page shows its small pill. */
	busy = false;
	/** @type {DocAnswer | null} */
	answer = null;
	/** Why it failed. */
	error = "";
	/** The language the document is in, once known. @type {string | null} */
	language = null;
	/** @type {Doc} */
	#doc = {};
	/** What failed was asking freshly: Retry does that again. */
	#fresh = false;
	/** Counts the runs, so that a run that was given up doesn't change the page when it ends. */
	#run = 0;
	#client;

	/** @param {{ client: TranslateClient, prefs: TranslationPrefs, contact: string | null }} options `contact` is who it is from, for the rules; null when nobody can be named */
	constructor({ client, prefs, contact }) {
		super();
		this.#client = client;
		this.prefs = prefs;
		this.contact = contact;
	}

	/** Looks at the document and asks, translates at once or stays quiet, as the rules say. @param {Doc} doc */
	open(doc) {
		this.#doc = doc;
		this.language = documentLanguage(doc);
		if (!/\p{L}/u.test((doc.subject ?? "") + readableText(doc, true))) return; // no words
		this.#follow();
		const { contacts, languages, offer } = this.prefs.settings;
		const matters = !contacts[this.contact ?? ""] && (offer || Object.values(languages).includes("Always"));
		if (!this.language && matters) void this.#identify();
	}

	/** Does what the rules say about this language. */
	#follow() {
		const decision = decide(this.prefs.settings, this.language, this.contact);
		if (decision === "auto") this.translate();
		else if (decision === "offer") this.#show({ phase: "offer" });
	}

	/** Asks the server for the language. Quietly: nobody asked for it, and if it fails there is just no bar. */
	async #identify() {
		const [run, doc] = [this.#run, this.#doc];
		const language = await this.#client.language(doc, this.prefs.settings.target).catch(() => null);
		if (!language || run !== this.#run || doc !== this.#doc) return;
		this.language = language;
		this.#follow();
	}

	/** Shows the translation: at once if this page has it already, else when the server answers. */
	translate() {
		const known = this.#client.known(this.#doc, this.prefs.settings.target);
		if (known) this.#show({ phase: "translated", answer: known });
		else void this.#ask(false);
	}

	/** Asks the LLM again; the present translation stays until the new one is there. */
	retranslate() {
		void this.#ask(true);
	}

	/** After a failure: the same again. */
	retry() {
		void this.#ask(this.#fresh);
	}

	showOriginal() {
		this.#show({ phase: "offer" });
	}

	/** Closes the bar. */
	dismiss() {
		this.#show({ phase: "idle" });
	}

	/** Whom a rule of this kind is about here; null when unknown. @param {"languages" | "contacts"} kind */
	#key(kind) {
		return kind === "contacts" ? this.contact : this.language;
	}

	/** @param {"languages" | "contacts"} kind */
	rule(kind) {
		return this.prefs.settings[kind][this.#key(kind) ?? ""] ?? null;
	}

	/** Makes or removes a standing choice, and does what it says here too. @param {"languages" | "contacts"} kind @param {Rule | null} rule */
	setRule(kind, rule) {
		const key = this.#key(kind);
		if (!key) return;
		this.prefs.setRule(kind, key, rule);
		if (rule === "Always" && this.phase !== "translated") this.translate();
		else if (rule === "Never") this.dismiss();
		else this.changed();
	}

	/** @param {boolean} fresh */
	async #ask(fresh) {
		const { target } = this.prefs.settings;
		this.#fresh = fresh;
		this.#show(fresh && this.answer ? { phase: "translated", answer: this.answer, busy: true } : { phase: "working", busy: true });
		const run = this.#run;
		try {
			const answer = await this.#client.translate(this.#doc, target, fresh);
			if (run !== this.#run) return;
			this.language ??= answer.from; // too short to tell here
			if (this.language === target) this.dismiss();
			else this.#show({ phase: "translated", answer });
		} catch (e) {
			// What was translated before stays.
			if (run === this.#run) this.#show({ phase: "failed", answer: this.answer, error: problem(e) });
		}
	}

	/** @param {{ phase: DocumentTranslation["phase"], busy?: boolean, answer?: DocAnswer | null, error?: string }} state */
	#show({ phase, busy = false, answer = null, error = "" }) {
		this.#run++;
		Object.assign(this, { phase, busy, answer, error });
		this.changed();
	}
}

// ---- drawing (styled by translate.css) ----

/**
 * An element with properties and children; strings become text, never markup.
 * @template {keyof HTMLElementTagNameMap} K
 * @param {K} tag @param {string} name its class @param {Record<string, any>} [props] @param {(Node | string)[]} children
 * @returns {HTMLElementTagNameMap[K]}
 */
function el(tag, name, props = {}, ...children) {
	const e = document.createElement(tag);
	if (name) e.className = name;
	for (const [key, value] of Object.entries(props)) key.includes("-") || key === "role" ? e.setAttribute(key, value) : (/** @type {any} */ (e)[key] = value);
	e.append(...children);
	return e;
}

/**
 * Chrome's translate bar, for the top of a document: "Translate from Armenian to English?" with a Translate
 * button , an X, and a menu of standing choices, Retranslate (once translated) and the settings.
 * @param {DocumentTranslation} t
 * @param {{ what: string, contact: string, onSettings: () => void }} options `what` the document is, and the sender's name
 */
export function translateBar(t, { what, contact, onSettings }) {
	const text = el("span", "coco-tr-text", { role: "status" });
	const action = el("button", "coco-tr-action", { type: "button" });
	const more = el("button", "coco-tr-more", { type: "button", "aria-label": "Translation options", title: "Translation options", "aria-haspopup": "menu", "aria-expanded": "false" }, "文A");
	const not = el("button", "coco-tr-not", { type: "button", "aria-label": "Not now", title: "Not now", onclick: () => t.dismiss() }, "×");
	const menu = el("div", "coco-tr-menu", { role: "menu", hidden: true, "aria-label": "Translation options" });
	const bar = el("div", "coco-tr-bar", { role: "region", "aria-label": "Translation" }, el("span", "coco-tr-options", {}, more, menu), text, el("span", "coco-tr-buttons", {}, action, not));

	const items = () => /** @type {HTMLElement[]} */ ([...menu.children]);
	const outside = (/** @type {Event} */ e) => {
		if (!menu.parentElement?.contains(/** @type {Node} */ (e.target))) close();
	};
	const close = () => {
		menu.hidden = true;
		more.setAttribute("aria-expanded", "false");
		document.removeEventListener("pointerdown", outside);
		window.removeEventListener("blur", close);
	};
	const item = (/** @type {string} */ label, /** @type {() => void} */ onClick) =>
		el("button", "", { type: "button", role: "menuitem", tabIndex: -1, onclick: () => { close(); more.focus(); onClick(); } }, label);
	const rules = (/** @type {"languages" | "contacts"} */ kind, /** @type {string} */ name) =>
		/** @type {const} */ (["Always", "Never"]).map((rule) => {
			const on = t.rule(kind) === rule;
			return item(on ? `Stop ${rule.toLowerCase()} translating ${name}` : `${rule} translate ${name}`, () => t.setRule(kind, on ? null : rule));
		});
	const open = (last = false) => {
		menu.replaceChildren(
			...(t.language ? rules("languages", languageName(t.language)) : []),
			...(t.contact ? rules("contacts", contact) : []),
			...(t.phase === "translated" && !t.busy ? [item("Retranslate", () => t.retranslate())] : []),
			item("Translation settings", onSettings),
		);
		menu.hidden = false;
		menu.style.maxHeight = `${Math.max(120, innerHeight - menu.getBoundingClientRect().top - 8)}px`; // it scrolls in a low window
		more.setAttribute("aria-expanded", "true");
		items().at(last ? -1 : 0)?.focus();
		document.addEventListener("pointerdown", outside);
		window.addEventListener("blur", close); // a click into the document's iframe
	};
	more.onclick = () => (menu.hidden ? open() : close());
	more.onkeydown = (e) => {
		if (e.key !== "ArrowDown" && e.key !== "ArrowUp") return;
		e.preventDefault();
		open(e.key === "ArrowUp");
	};
	menu.onkeydown = (e) => {
		const all = items(), at = all.indexOf(/** @type {HTMLElement} */ (document.activeElement));
		const to = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: -1 }[e.key];
		if (to !== undefined) all.at(to % all.length)?.focus();
		else if (e.key === "Escape") { close(); more.focus(); }
		else if (e.key === "Tab") { close(); return; } // and the focus moves on
		else return;
		e.preventDefault();
	};

	/** The action button goes away while it works; the keyboard waits on the menu for the next one. */
	let returnFocus = false;
	t.subscribe(() => {
		const from = languageName(t.language ?? ""), to = languageName(t.answer?.target ?? t.prefs.settings.target);
		bar.hidden = t.phase === "idle";
		if (bar.hidden) return close();
		const [message, label, onClick] = /** @type {[string, string?, (() => void)?]} */ ({
			offer: [`Translate from ${from} to ${to}?`, "Translate", () => t.translate()],
			working: [from ? `Translating from ${from}…` : "Translating…"],
			translated: [t.answer?.truncated ? `Only the beginning is translated from ${from} to ${to}: this ${what} is very long` : `Translated from ${from} to ${to}`, "Show original", () => t.showOriginal()],
			failed: [`Couldn't translate: ${t.error}`, "Retry", () => t.retry()],
		}[/** @type {"offer" | "working" | "translated" | "failed"} */ (t.phase)]);
		if (text.textContent !== message) text.textContent = message;
		if (!label && document.activeElement === action) {
			more.focus();
			returnFocus = true;
		}
		action.hidden = !label;
		action.textContent = label ?? "";
		action.onclick = onClick ?? null;
		if (label && returnFocus) {
			if (document.activeElement === more) action.focus();
			returnFocus = false;
		}
	});
	return bar;
}

/**
 * A small pill that drops over the content while `t` is busy ("Translating…" with a spinner) and slides back up when it
 * is done. It takes no room; put it right below the bar.
 * @param {DocumentTranslation} t
 */
export function translatingPill(t) {
	const box = el("div", "coco-tr-pill", { "aria-hidden": "true" }, el("div", "", {}, el("span", "", {}, el("i", ""), "Translating…")));
	t.subscribe(() => box.classList.toggle("on", t.busy));
	return box;
}

/**
 * The "Translation" section of an app's settings: whether to offer, the language to translate into, and the standing
 * choices made from the bar, each changeable or removable.
 * @param {TranslationPrefs} prefs
 * @param {{ what: string, contactName?: (key: string) => string }} options `contactName` makes a contact key readable
 */
export function translationSettings(prefs, { what, contactName = (key) => key.slice(key.indexOf(":") + 1) }) {
	const offer = el("input", "", { type: "checkbox", role: "switch", onchange: () => prefs.setOffer(offer.checked) });
	const targets = [...new Set([prefs.settings.target, deviceLanguage(), ...COMMON_LANGUAGES])].map((code) => el("option", "", { value: code }, languageName(code)));
	const target = el("select", "", { onchange: () => prefs.setTarget(target.value) }, ...targets.sort((a, b) => a.text.localeCompare(b.text)));
	const rules = el("div", "");
	const empty = el("p", "", {}, `Choose "Always translate" or "Never translate" in the menu at the start of the bar and it shows up here.`);

	/** One rule's row. @param {"languages" | "contacts"} kind @param {string} key */
	const row = (kind, key) => {
		const name = kind === "languages" ? languageName(key) : contactName(key);
		const pick = el("select", "", { "aria-label": `Translate ${name}`, onchange: () => prefs.setRule(kind, key, /** @type {Rule | ""} */ (pick.value) || null) },
			...[["Always", "Always translate"], ["Never", "Never translate"], ["", "Ask"]].map(([value, label]) => el("option", "", { value }, label)));
		return { name, pick, update: () => (pick.value = prefs.settings[kind][key]), line: el("div", "coco-tr-row", {}, el("span", "", {}, name), pick) };
	};
	/** @type {ReturnType<typeof row>[]} */
	let rows = [];
	let shown = "";
	prefs.subscribe(() => {
		const s = prefs.settings, keys = [Object.keys(s.languages), Object.keys(s.contacts)];
		offer.checked = s.offer;
		target.value = s.target;
		// Rows are only drawn again when one came or went: the select being used keeps its focus.
		if (shown !== (shown = JSON.stringify(keys))) {
			rows = [keys[0].map((k) => row("languages", k)), keys[1].map((k) => row("contacts", k))].flatMap((part) => part.sort((a, b) => a.name.localeCompare(b.name)));
			rules.replaceChildren(...rows.map((r) => r.line));
			empty.hidden = rows.length > 0;
		}
		for (const r of rows) r.update();
	});
	return el("div", "coco-tr-settings", { role: "group", "aria-label": "Translation" },
		el("h3", "", {}, "Translation"),
		el("label", "coco-tr-row", {}, el("span", "", {}, "Offer to translate"), offer),
		el("p", "", {}, `A ${what} in another language gets a bar with a Translate button. Translations are made on Coco's server and kept there; these settings are kept in this browser.`),
		el("label", "coco-tr-row", {}, el("span", "", {}, "Translate into"), target),
		empty, rules);
}
