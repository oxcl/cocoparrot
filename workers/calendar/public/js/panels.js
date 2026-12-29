// The dialogs beside the calendar: importing a file, the date converter and the settings.
import { describeRule, fromDayNumber, isTimeZone, parseRule, wallMinutes } from "../lib/calendar.js";
import { ALARM_NOTE, alertsEditor } from "./alerts.js";
import { bothDates, CALENDAR_NAMES, dateText, dayNumber, isoOf, monthPicker, readDate, whenLines } from "./dates.js";
import { COLORS } from "./editor.js";
import { api, confirm, dialog, field, h, iconButton, run, toast } from "./util.js";

// ---------- .ics ----------

/** A file button and a drop target, then what is in the file before anything is stored. */
export function openImport(app, file) {
	const input = h("input", { type: "file", accept: ".ics,text/calendar", "aria-label": "Choose an .ics file", onchange: () => input.files[0] && read(input.files[0]) });
	const preview = h("div", {});
	const save = h("button", { type: "button", class: "btn primary", hidden: true }, "Import");
	const own = app.calendars.filter((c) => c.kind === "own");
	const target = h("select", { class: "input", "aria-label": "Calendar" }, own.map((c) => h("option", { value: c.id, selected: c.isDefault }, c.name)));

	const read = (f) =>
		run(async () => {
			save.hidden = true;
			preview.replaceChildren();
			if (f.size > 1024 * 1024) throw new Error("The file is larger than 1 MB");
			const ics = await f.text();
			const found = await api("/ics/parse", "POST", { ics });
			const cancels = found.method === "CANCEL";
			preview.replaceChildren(
				h("h3", {}, cancels ? `${f.name} cancels` : `In ${f.name}`),
				...found.events.map((e) =>
					h(
						"div",
						{ class: "found" },
						h("b", {}, e.title || "(No title)"),
						whenLines(wallMinutes(e.start), wallMinutes(e.end), e.allDay).map((line) => h("div", {}, line)),
						e.allDay ? (e.start < isoOf(dayNumber(e.end) - 1) ? h("div", {}, "All day") : "") : h("div", { class: "muted" }, e.timeZone),
						e.rrule && parseRule(e.rrule) ? h("div", { class: "muted" }, describeRule(parseRule(e.rrule), e.start)) : "",
						e.location ? h("div", { class: "muted" }, e.location) : "",
					),
				),
				found.events.length ? "" : h("p", { class: "muted" }, "No events in this file"),
				...found.notes.map((n) => h("p", { class: "muted" }, n)),
				found.events.length ? field("Add to", target) : "",
			);
			save.hidden = !found.events.length;
			save.textContent = cancels ? "Remove them" : "Import";
			save.onclick = () =>
				run(async () => {
					const done = await api("/ics/import", "POST", { ics, calendarId: target.value });
					el.close();
					toast(`${done.created} added, ${done.updated} updated, ${done.removed} removed${done.notes.length ? `. ${done.notes.join(" ")}` : ""}`);
					await app.load();
				});
		});

	const el = dialog("Import an .ics file", [h("p", { class: "muted" }, "Choose a file or drop it on this window."), input, preview], { actions: [save] });
	if (file) read(file);
}

// ---------- Date converter ----------

export function openConverter(app) {
	let n = app.anchor;
	const result = h("p", { class: "result", role: "status" });
	const sides = Object.keys(CALENDAR_NAMES).map((cal) => {
		const input = h("input", { class: "input", "aria-label": `${CALENDAR_NAMES[cal]} date`, placeholder: cal === "jalali" ? "1405/10/3 or 3 Dey 1405" : "2026-12-24 or 24 Dec 2026" });
		const holder = h("div", {});
		input.addEventListener("input", () => {
			const read = readDate(input.value, cal);
			input.classList.toggle("bad", read === null && input.value.trim() !== "");
			if (read !== null) show(read, cal);
		});
		return { cal, input, holder, el: h("div", { class: "one" }, h("h3", {}, CALENDAR_NAMES[cal]), input, holder) };
	});
	/** `typing` is the calendar whose field the user is writing in: it keeps its text. */
	const show = (next, typing) => {
		n = next;
		for (const s of sides) {
			const d = fromDayNumber(s.cal, n);
			if (s.cal !== typing) {
				s.input.value = `${d.y}/${d.m}/${d.d}`;
				s.input.classList.remove("bad");
			}
			s.holder.replaceChildren(monthPicker({ cal: s.cal, value: n, today: app.today, first: app.firstDay, onpick: (v) => show(v), yearSelect: true }));
		}
		const away = n - app.today;
		const distance = away === 0 ? "Today" : `${Math.abs(away)} ${Math.abs(away) === 1 ? "day" : "days"} ${away > 0 ? "from today" : "ago"}`;
		result.replaceChildren(h("b", {}, bothDates(n)), h("span", { class: "muted" }, ` ${distance}`));
	};
	const el = dialog("Date converter", [result, h("div", { class: "converter" }, sides.map((s) => s.el))], {
		cls: "wide",
		actions: [h("button", { type: "button", class: "btn primary", onclick: () => (el.close(), app.go("day", n)) }, "Show this day")],
	});
	show(n);
}

// ---------- Settings ----------

export function openSettings(app) {
	const body = h("div", { class: "settings" });
	const el = dialog("Settings", body, { cls: "wide" });
	/** Saves as it is changed, then shows what the server has. */
	const save = (path, method, value) =>
		run(async () => {
			await api(path, method, value);
			await app.load();
		});

	const alertsOf = (c, field, label, allDay) => {
		let timer;
		return [
			h("h4", {}, label),
			alertsEditor(c[field], allDay, (value) => {
				clearTimeout(timer);
				timer = setTimeout(() => save(`/calendars/${c.id}`, "PUT", { [field]: value }), 300);
			}),
		];
	};

	const calendarRow = (c) =>
		h(
			"div",
			{ class: "calendar" },
			h(
				"div",
				{ class: "line" },
				h("input", { type: "color", value: c.color, "aria-label": `Colour of ${c.name}`, onchange: (e) => save(`/calendars/${c.id}`, "PUT", { color: e.target.value }) }),
				h("input", { class: "input", value: c.name, "aria-label": "Name", maxLength: 100, onchange: (e) => e.target.value.trim() && save(`/calendars/${c.id}`, "PUT", { name: e.target.value }) }),
			),
			c.accountEmail ? h("div", { class: "muted" }, c.accountEmail) : "",
			c.error ? h("div", { class: "error" }, c.error) : "",
			c.kind === "own"
				? h(
						"div",
						{ class: "line" },
						c.isDefault
							? h("span", { class: "muted" }, "New events go here")
							: [
									h("button", { type: "button", class: "btn", onclick: async () => (await save(`/calendars/${c.id}`, "PUT", { isDefault: true }), draw()) }, "Make default"),
									h("button", { type: "button", class: "btn danger", onclick: async () => {
										if (!(await confirm(`Delete ${c.name} and all its events?`, "Delete"))) return;
										await save(`/calendars/${c.id}`, "DELETE");
										draw();
									} }, "Delete"),
								],
					)
				: "",
			c.kind === "birthdays"
				? h("div", { class: "muted" }, "When you are reminded of them is set in Coco Birthday.")
				: c.kind === "pills"
					? "" // Coco Pills decides when a dose rings.
					: h("details", {}, h("summary", {}, "Default alerts"), alertsOf(c, "alerts", "Events with a time", false), alertsOf(c, "allDayAlerts", "All-day events", true)),
		);

	const phones = h("div", {});
	const drawPhones = () =>
		run(async () => {
			const { devices } = await api("/devices");
			phones.replaceChildren(
				...devices.map((d) =>
					h(
						"div",
						{ class: "line phone" },
						h("span", {}, d.name, h("small", {}, `Seen ${dateText("gregorian", dayNumber(new Date(d.lastSeenAt).toISOString()))}${d.push ? "" : " · no notifications"}`)),
						iconButton("close", `Remove ${d.name}`, async () => (await run(() => api(`/devices/${d.id}`, "DELETE")), drawPhones())),
					),
				),
				devices.length ? "" : h("p", { class: "muted" }, "No phone has signed in yet"),
			);
		});

	const draw = () => {
		const { settings } = app;
		const zone = h("input", { class: "input", value: settings.timeZone, list: "zones", "aria-label": "Time zone", onchange: () => (isTimeZone(zone.value) ? save("/settings", "PUT", { timeZone: zone.value }) : toast("Unknown time zone", { error: true })) });
		const here = Intl.DateTimeFormat().resolvedOptions().timeZone;
		const name = h("input", { class: "input", placeholder: "Name", "aria-label": "Name of the new calendar", maxLength: 100 });
		const color = h("input", { type: "color", value: COLORS[3], "aria-label": "Colour of the new calendar" });
		body.replaceChildren(
			field("Week starts on", h("select", { class: "input", onchange: (e) => save("/settings", "PUT", { weekStart: e.target.value }) }, ["saturday", "sunday", "monday"].map((d) => h("option", { value: d, selected: d === settings.weekStart }, d[0].toUpperCase() + d.slice(1))))),
			field("Time zone", zone),
			here === settings.timeZone ? "" : h("button", { type: "button", class: "btn", onclick: async () => (await save("/settings", "PUT", { timeZone: here }), draw()) }, `Use this computer's: ${here}`),
			h("h3", {}, "Calendars"),
			h("p", { class: "muted small" }, ALARM_NOTE),
			...app.calendars.map(calendarRow),
			h(
				"form",
				{ class: "line", onsubmit: async (e) => {
					e.preventDefault();
					if (!name.value.trim()) return;
					await save("/calendars", "POST", { name: name.value, color: color.value });
					draw();
				} },
				color,
				name,
				h("button", { class: "btn" }, "New calendar"),
			),
			h("h3", {}, "Phones"),
			phones,
			h("button", { type: "button", class: "btn", onclick: () => run(async () => {
				const r = await api("/test-push", "POST", {});
				toast(r.delivered ? `Sent to ${r.delivered} ${r.delivered === 1 ? "phone" : "phones"}` : "No phone could be reached");
			}) }, "Send a test notification"),
			h("h3", {}, "Account"),
			h("form", { method: "post", action: "logout", class: "line" }, h("span", {}, `Signed in as ${app.user}`), h("button", { class: "btn" }, "Sign out")),
		);
		drawPhones();
	};
	draw();
}
