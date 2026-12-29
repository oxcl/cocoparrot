// The invitation card of a message (docs/mail/API.md "Calendar invitations") and what its buttons do. Everything in it was
// written by a stranger: `coco.h` puts it in as text, never as markup.
import { monthName } from "./calendar.js";

const { h, icon } = coco;

const CALENDAR_URL = "https://calendar.cocoparrot.com";
const HEADINGS = { REQUEST: "Invitation", CANCEL: "Cancelled", REPLY: "Answer to an invitation", COUNTER: "Another time proposed" };
const ANSWERS = { accepted: "Yes", tentative: "Maybe", declined: "No" };

const parts = (ms, locale, options) => Object.fromEntries(new Intl.DateTimeFormat(locale, options).formatToParts(ms).map((p) => [p.type, p.value]));

/** "Thu, 24 December 2026 · 3 Dey 1405" */
export function dayText(ms, timeZone) {
	const g = parts(ms, "en-GB", { weekday: "short", day: "numeric", month: "long", year: "numeric", timeZone });
	const s = parts(ms, "en-US-u-ca-persian-nu-latn", { day: "numeric", month: "numeric", year: "numeric", timeZone });
	return `${g.weekday}, ${g.day} ${g.month} ${g.year} · ${s.day} ${monthName("jalali", Number(s.month))} ${s.year}`;
}

/** The lines that say when, in `timeZone` (default: the browser's). All-day events are whole dates, the same everywhere. */
export function whenLines(e, timeZone) {
	if (e.allDay) {
		const first = dayText(e.startAt, "UTC"), last = dayText(Math.max(e.startAt, e.endAt - 86_400_000), "UTC");
		return first === last ? [first, "All day"] : [`${first} –`, last, "All day"];
	}
	const time = (ms) => new Intl.DateTimeFormat("en-GB", { hour: "2-digit", minute: "2-digit", timeZone }).format(ms);
	const first = dayText(e.startAt, timeZone), last = dayText(e.endAt, timeZone);
	if (e.endAt === e.startAt) return [first, time(e.startAt)];
	return first === last ? [first, `${time(e.startAt)} – ${time(e.endAt)}`] : [`${first}, ${time(e.startAt)} –`, `${last}, ${time(e.endAt)}`];
}

/** The buttons: `{ id, text, on }`. "accepted", "tentative" and "declined" answer, "import" adds, updates or removes. */
export function inviteActions(invite, scopes) {
	if (invite.canRespond && scopes.includes("send")) {
		const answer = invite.events.find((e) => e.response)?.response;
		return Object.entries(ANSWERS).map(([id, text]) => ({ id, text, on: id === answer }));
	}
	if (!scopes.includes("organize")) return [];
	const ours = invite.events.filter((e) => !e.calendar?.external); // Google and Outlook keep theirs up to date themselves
	if (invite.method === "CANCEL") return ours.some((e) => e.eventId) ? [{ id: "import", text: "Remove from calendar" }] : [];
	if (!["PUBLISH", "REQUEST", "ADD"].includes(invite.method)) return [];
	if (ours.some((e) => !e.eventId)) {
		const all = invite.events.length + invite.more;
		return [{ id: "import", text: all > 1 ? `Add all ${all} events to calendar` : "Add to calendar" }];
	}
	return ours.some((e) => e.outdated) ? [{ id: "import", text: "Update" }] : [];
}

const person = (p) => [p.name || p.email, p.name ? h("span", { class: "muted small" }, ` ${p.email}`) : null];
const line = (name, ...content) => h("div", { class: "line" }, icon(name), h("span", { class: "wrap", dir: "auto" }, content));

function eventBlock(e) {
	return h(
		"div",
		{ class: "event" },
		h("b", { class: "wrap", dir: "auto" }, e.title || "(no title)"),
		whenLines(e).map((text) => h("div", {}, text)),
		e.repeats ? h("div", {}, e.repeatText || "Repeats") : null,
		e.location ? line("place", e.location) : null,
		/^https?:\/\//i.test(e.url) ? line("link", h("a", { href: e.url, target: "_blank", rel: "noopener noreferrer nofollow" }, e.url)) : null,
		e.organizer ? line("user", "Organizer: ", person(e.organizer)) : null,
		e.attendees.length
			? h(
					"details",
					{ open: e.attendees.length <= 5 },
					h("summary", {}, e.attendees.length === 1 ? "1 guest" : `${e.attendees.length} guests`),
					h("ul", {}, e.attendees.map((a) => h("li", { class: "wrap", dir: "auto" }, person(a), `${a.self ? " (you)" : ""}: ${ANSWERS[a.status] ?? "no answer yet"}`))),
				)
			: null,
		e.calendar ? line("calendar", `In your calendar “${e.calendar.name}”. `, h("a", { href: CALENDAR_URL, target: "_blank", rel: "noopener" }, "Open Coco Calendar")) : null,
	);
}

/** The card of `message.invite`. An answer shows at once and is put back if it fails. `post(action, body)` calls the API. */
export function inviteCard(message, scopes, post) {
	const card = h("section", { class: "invite", "aria-label": "Invitation" });
	const draw = (invite, busy) => {
		const actions = inviteActions(invite, scopes);
		const run = async (id) => {
			const answer = id !== "import";
			draw(answer ? { ...invite, events: invite.events.map((e) => ({ ...e, response: id })) } : invite, true);
			try {
				message.invite = await (answer ? post("respond", { response: id }) : post("import", {}));
			} catch (e) {
				coco.toast(e.message, { error: true });
			}
			draw(message.invite, false);
			card.querySelector(`[data-invite="${id}"]`)?.focus();
		};
		card.replaceChildren(
			h("div", { class: "muted small" }, HEADINGS[invite.method] ?? (invite.events.length + invite.more > 1 ? "Events" : "Event")),
			...invite.events.map(eventBlock),
			...(invite.more ? [h("div", { class: "muted small" }, `and ${invite.more} more`)] : []),
			...invite.notes.map((note) => h("div", { class: "muted small wrap" }, note)),
			...(actions.length
				? [
						h(
							"div",
							{ class: "actions" },
							actions.map((a) => h("button", { type: "button", class: a.on || a.id === "import" ? "btn primary" : "btn", "data-invite": a.id, "aria-pressed": a.id === "import" ? null : String(a.on), disabled: busy, onclick: () => run(a.id) }, a.text)),
						),
					]
				: []),
		);
	};
	draw(message.invite, false);
	return card;
}
