import { Actions, Button, ChipChoice, Choice, Form, FormEnd, Group, LogoutForm, textOf, textsOf, type AnswerGroup } from "@coco/web-ui/pages";
import { HttpError } from "../lib";
import { MAX_HOURS, updateSettings } from "../settings";
import { loadPeople } from "./people-data";
import { hourText, plural } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";

const DAYS_AHEAD = [0, 1, 2, 3, 5, 7, 10, 14, 21, 28];

/** The choices for "days ahead", with the saved number among them when the phone chose another. */
const daysAhead = (saved: number) =>
	[...new Set([...DAYS_AHEAD, saved])].sort((a, b) => a - b).map((d) => [String(d), d === 0 ? "Only on the day" : `${plural(d, "day")} before`] as const);

/** Every time zone by region, with the saved one even if the list knows it by another name. */
function timeZones(saved: string): AnswerGroup[] {
	const regions = new Map<string, [string, string][]>();
	for (const zone of new Set([...Intl.supportedValuesOf("timeZone"), "UTC", saved])) {
		const region = zone.includes("/") ? zone.split("/")[0] : "Other";
		regions.set(region, [...(regions.get(region) ?? []), [zone, zone.replaceAll("_", " ")]]);
	}
	return [...regions].map(([group, options]) => ({ group, options }));
}

const HOURS = Array.from({ length: 24 }, (_, h) => [String(h), hourText(h)] as const);

async function settingsPage(c: Ctx): Promise<Response> {
	const { settings } = await loadPeople(c, uid(c));
	return show(
		c,
		{ title: "Settings", path: "/settings", section: "settings" },
		<>
			<Form action="/settings" saves>
				<Group title="Reminders" about="Your phone reminds you: of everyone on the day, of starred people also a few days ahead. Install Coco Birthday there and sign in, and Coco Cloud, which rings.">
					<ChipChoice name="notifyHours" label="Remind me at" many value={settings.notifyHours.map(String)} options={HOURS} hint={`Up to ${MAX_HOURS} hours. At each one you are reminded again.`} />
					<Choice name="daysBefore" label="Starred people" value={String(settings.daysBefore)} options={daysAhead(settings.daysBefore)} hint="And on the day, like everyone." />
					<Choice name="timeZone" label="Time zone" value={settings.timeZone} options={timeZones(settings.timeZone)} hint="Says what day it is for you. The app on your phone keeps it right." />
					<FormEnd save="Save" />
				</Group>
			</Form>
			<Group title="Your account" about="Your password, two-step verification and where you are signed in are the business of Coco Auth.">
				<p>
					Signed in as <b>{c.get("identity").username}</b>
				</p>
				<Actions>
					<Button href={c.env.AUTH_CONSOLE_URL} away icon="away">
						Open Coco Auth
					</Button>
					<LogoutForm action="/logout" />
				</Actions>
			</Group>
		</>,
	);
}

export function settingsPages(web: Web): void {
	web.get("/settings", settingsPage);
	onPost(
		web,
		"/settings",
		async (c, form) => {
			const notifyHours = textsOf(form, "notifyHours").map(Number);
			if (!notifyHours.length || notifyHours.length > MAX_HOURS) throw new HttpError(400, `Choose 1 to ${MAX_HOURS} hours`);
			await updateSettings(c.env, uid(c), { timeZone: textOf(form, "timeZone"), notifyHours, daysBefore: Number(textOf(form, "daysBefore")) });
			return { to: "/settings", says: "Saved" };
		},
		settingsPage,
	);
}
