// The phones and how each is told about changes, the time zone, and the account.
import { isSupported, type PushTransport } from "@coco/push";
import { Act, Button, CardHead, Choice, Form, Group, IconTile, textOf, type Tone } from "@coco/web-ui/pages";
import { listDevices, removeDevice } from "../devices";
import { HttpError } from "../lib";
import { pushToUser, testPush, type PushResult } from "../push";
import { getSettings, updateSettings, validTimeZone } from "../settings";
import { dayText, nearDay } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";

/** How a phone is told about changes, in the person's words. */
const REACHED: Record<PushTransport, { tone: Tone; label: string; meaning: string }> = {
	fcm: { tone: "green", label: "Google push", meaning: "Google's push service tells it about changes at once." },
	unified: { tone: "green", label: "Through Coco Hub", meaning: "Another app on the phone, such as Coco Hub, receives for all apps, so changes arrive at once." },
	socket: { tone: "green", label: "Always connected", meaning: "The app keeps a connection open, so changes arrive at once." },
	none: { tone: "neutral", label: "Checks now and then", meaning: "It hears about changes when the app is opened, and every few hours." },
};

/** Every time zone, with the current one even if the list doesn't have it under that name. */
const zones = (current: string) => [...new Set([...Intl.supportedValuesOf("timeZone"), "UTC", current])].sort().map((z) => [z, z.replaceAll("_", " ")] as const);

const phones = (n: number) => `${n} ${n === 1 ? "phone" : "phones"}`;

/** What a test notification came to, in words. A 502 when nobody gets it. */
function testText({ devices, delivered, waiting }: PushResult): string {
	if (!devices) throw new HttpError(502, "No phone can be reached yet");
	const said = [];
	if (delivered) said.push(`Reached ${delivered} of ${phones(devices)}`);
	if (waiting) said.push(`${phones(waiting)} ${waiting === 1 ? "gets it when it connects" : "get it when they connect"}`);
	if (!said.length) throw new HttpError(502, `Couldn't reach ${phones(devices)}`);
	return said.join(". ");
}

async function settingsPage(c: Ctx): Promise<Response> {
	const [{ timeZone: tz }, devices] = await Promise.all([getSettings(c.env, uid(c)), listDevices(c.env, uid(c))]);
	return show(
		c,
		{ title: "Settings", path: "/settings", section: "settings" },
		<>
			<Group title="Phones" about="Where the app is signed in, and how each phone hears about changes. That is chosen on the phone, in its settings.">
				{devices.length === 0 && <p class="muted">No phone yet. Alarms ring on a phone: sign in to the Coco Pills app and it appears here.</p>}
				{devices.map((d) => {
					const how = REACHED[d.push];
					return (
						<CardHead lead={<IconTile name="phone" tone={how.tone} />} title={d.name} end={<Act action={`/settings/devices/${d.id}/remove`} label="Remove" icon="trash" />}>
							<div>{how.label}</div>
							<div class="muted">{isSupported(c.env, d.push) ? how.meaning : "This server can't send it that way."}</div>
							<div class="muted">Last seen {nearDay(d.lastSeenAt, tz) ?? dayText(d.lastSeenAt, tz)}</div>
						</CardHead>
					);
				})}
				{devices.length > 0 && (
					<div class="actions">
						<Act action="/settings/test-push" label="Send a test notification" icon="bell" />
					</div>
				)}
			</Group>
			<Form action="/settings">
				<Group title="Time zone" about="For these pages. A phone uses its own.">
					<Choice name="timeZone" label="Show and answer doses in" value={tz} options={zones(tz)} />
					<Button icon="check">Save the time zone</Button>
				</Group>
			</Form>
			<Group title="Your account" about="Password, two-step verification and sessions are in Coco Auth.">
				<p>
					Signed in as <b>{c.get("identity").username}</b>
				</p>
				<Button href={c.env.AUTH_CONSOLE_URL} icon="user">
					Open Coco Auth
				</Button>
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
			const timeZone = textOf(form, "timeZone").trim();
			if (!validTimeZone(timeZone)) throw new HttpError(400, "That is not a time zone (use a name like Europe/Berlin)");
			await updateSettings(c.env, uid(c), { timeZone });
			return { to: "/settings", says: "Changes saved" };
		},
		settingsPage,
	);

	onPost(web, "/settings/test-push", async (c) => ({ to: "/settings", says: testText(await pushToUser(c.env, uid(c), testPush)) }));

	onPost(web, "/settings/devices/:id/remove", async (c) => {
		await removeDevice(c.env, uid(c), c.req.param("id")!);
		return { to: "/settings", says: "Phone removed" };
	});
}
