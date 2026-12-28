// Everything about one event, and what can be done with it.
import { describeRule, parseRule } from "../lib/calendar.js";
import { ALARM_NOTE, alertsEditor, alertText } from "./alerts.js";
import { whenLines } from "./dates.js";
import { openEditor, removeEvent, setDone } from "./editor.js";
import { api, dialog, h, link, linked, run, toast } from "./util.js";
import { ageText, titleOf } from "./views.js";

const ANSWERS = { accepted: "Yes", tentative: "Maybe", declined: "No", "needs-action": "Not answered" };

/** The popover of the occurrence `e`, next to the element that was clicked. */
export async function openPopover(app, e, anchor) {
	const external = e.calendar?.kind === "external";
	// A replaced occurrence says nothing about the rule: its series does.
	const rrule = e.rrule ?? (e.calendar?.kind === "own" && e.seriesId ? (await api(`/events/${e.seriesId}`)).rrule : null);
	const mine = e.editable ? null : (await api(`/events/${e.id}/alerts`)).alerts;
	const alerts = mine ?? e.alerts ?? (e.allDay ? e.calendar.allDayAlerts : e.calendar.alerts);

	const section = (title, ...content) => h("div", { class: "section" }, h("h3", {}, title), content);
	const answer = (response) =>
		run(async () => {
			await api(`/events/${e.id}/respond`, "POST", { response });
			el.close();
			toast("Answer sent");
			await app.load();
		});

	const myAlerts = () => {
		const editor = alertsEditor(alerts, e.allDay);
		const save = (value) =>
			run(async () => {
				await api(`/events/${e.id}/alerts`, "PUT", { alerts: value });
				box.close();
				el.close();
				toast("Alerts saved");
			});
		const box = dialog("My alerts", [editor, h("p", { class: "muted small" }, `For every time of this event. ${ALARM_NOTE}`)], {
			actions: [
				mine ? h("button", { type: "button", class: "btn", onclick: () => save(null) }, "Use the calendar's") : "",
				h("button", { type: "button", class: "btn primary", onclick: () => save(editor.value()) }, "Save"),
			],
		});
	};

	const when = whenLines(e.from, e.to, e.allDay, e.person?.calendar);
	if (!e.allDay && e.timeZone !== app.settings.timeZone) when.push(`Set in ${e.timeZone}: ${[...new Set([e.start.slice(11), e.end.slice(11)])].join(" – ")}`);

	const body = [
		h("div", { class: "when-text" }, when.map((line) => h("div", {}, line))),
		rrule && parseRule(rrule) ? h("div", { class: "muted" }, describeRule(parseRule(rrule), e.start)) : "",
		!rrule && external && e.seriesId ? h("div", { class: "muted" }, "Repeats") : "",
		ageText(e) ? h("div", {}, ageText(e)) : "",
		e.status === "tentative" ? h("div", { class: "muted" }, "Tentative") : "",
		e.doneAt === null ? "" : h("div", { class: "muted" }, "Done"),
		e.location ? h("div", {}, linked(e.location)) : "",
		e.url ? h("div", {}, link(e.url, e.url)) : "",
		e.link ? h("div", {}, link(e.link, `Open in ${e.calendar.provider === "microsoft" ? "Outlook" : "Google Calendar"}`)) : "",
		e.notes ? h("div", { class: "notes" }, linked(e.notes)) : "",
		h("div", { class: "cal-name", vars: { "--c": e.calendar.color } }, h("i", {}), e.calendar.name, e.calendar.accountEmail ? ` · ${e.calendar.accountEmail}` : ""),
		e.organizer ? section("Organizer", h("div", {}, e.organizer.name || e.organizer.email), e.organizer.name ? h("div", { class: "muted" }, e.organizer.email) : "") : "",
		e.attendees.length
			? section(
					"People",
					e.attendees.map((a) => h("div", { class: "person" }, h("span", {}, a.name || a.email, a.self ? " (you)" : "", a.name && a.email ? h("small", {}, a.email) : ""), h("em", { class: a.status }, ANSWERS[a.status]))),
				)
			: "",
		e.response && external
			? section(
					"Going?",
					h(
						"div",
						{ class: "answers" },
						["accepted", "tentative", "declined"].map((r) => h("button", { type: "button", class: e.response === r ? "btn primary" : "btn", "aria-pressed": String(e.response === r), onclick: () => answer(r) }, ANSWERS[r])),
					),
				)
			: "",
		e.response && !external ? h("div", {}, `Your answer: ${ANSWERS[e.response]}`) : "",
		e.calendar.kind === "pills" ? h("div", { class: "muted" }, "Rings on the phone, as set in Coco Pills") : section(
			"Alerts",
			alerts.length ? alerts.map((a) => h("div", {}, alertText(a, e.allDay))) : h("div", { class: "muted" }, "None"),
			e.editable ? "" : h("button", { type: "button", class: "btn", onclick: myAlerts }, "Change my alerts"),
		),
	];

	const actions = [
		h("a", { class: "btn", href: `api/v1/events/${e.id}/ics`, download: "event.ics" }, "Export .ics"),
		...(e.editable
			? [
					h("button", { type: "button", class: "btn danger", onclick: () => run(async () => (await removeEvent(app, e)) && el.close()) }, "Delete"),
					h("button", { type: "button", class: e.kind === "reminder" ? "btn" : "btn primary", onclick: () => (el.close(), run(() => openEditor(app, e))) }, "Edit"),
					e.kind === "reminder"
						? h("button", { type: "button", class: "btn primary", onclick: () => run(async () => (await setDone(app, e, e.doneAt === null), el.close())) }, e.doneAt === null ? "Done" : "Not done")
						: "",
				]
			: []),
	];

	const el = dialog(titleOf(e), body, { cls: "pop", actions });
	el.style.setProperty("--c", e.shade);
	el.addEventListener("click", (ev) => ev.target === el && el.close());
	place(el, anchor);
}

/** Beside what was clicked, inside the window; narrow screens show it as a sheet at the bottom (app.css). */
function place(el, anchor) {
	if (!anchor?.isConnected || matchMedia("(max-width: 719.9px)").matches) return;
	const a = anchor.getBoundingClientRect();
	const { width, height } = el.getBoundingClientRect();
	const right = a.right + 8 + width <= innerWidth - 8;
	const left = right ? a.right + 8 : Math.max(8, a.left - width - 8);
	el.style.margin = "0";
	el.style.left = `${left}px`;
	el.style.top = `${Math.max(8, Math.min(a.top, innerHeight - height - 8))}px`;
}
