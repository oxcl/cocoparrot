import { Act, Actions, Button, IconTile, type IconName, Row, Rows, textOf } from "@coco/web-ui/pages";
import { HttpError } from "@coco/worker-kit";
import { knownOf, turn } from "../apps";
import { type App, APPS, addressOf, isApp } from "../env";
import { type Ctx, onPost, show, type Web } from "./view";

/** What each app is for, for someone who hasn't used it. */
const ABOUT: Record<App, { name: string; icon: IconName; does: string }> = {
	messenger: { name: "Messenger", icon: "chat", does: "Chats with your own agents and people" },
	mail: { name: "Mail", icon: "mail", does: "All your mail accounts in one place" },
	calendar: { name: "Calendar", icon: "calendar", does: "Your appointments, with birthdays and pills among them" },
	jobs: { name: "Jobs", icon: "briefcase", does: "Finds jobs and keeps track of your applications" },
	birthday: { name: "Birthday", icon: "cake", does: "Reminds you of birthdays, in time for a present" },
	pills: { name: "Pills", icon: "pill", does: "Your medicines, and when to take them" },
	dialer: { name: "Dialer", icon: "call", does: "Your calls and notes about them, on every phone" },
};

async function appsPage(c: Ctx): Promise<Response> {
	const { on } = await knownOf(c.env);
	return show(
		c,
		{ title: "Apps", path: "/", section: "apps", head: { about: "Turn on what you use. An app that is off does nothing on your server, and what it has stays." } },
		<Rows>
			{[...APPS]
				.sort((a, b) => ABOUT[a].name.localeCompare(ABOUT[b].name))
				.map((app) => (
					<Row
						lead={<IconTile name={ABOUT[app].icon} tone={on.has(app) ? "accent" : "neutral"} />}
						title={ABOUT[app].name}
						end={
							<Actions>
								{on.has(app) && (
									<Button href={`${addressOf(c.env, app)}/`} away>
										Open
									</Button>
								)}
								<Act action={`/apps/${app}`} label={on.has(app) ? "Turn off" : "Turn on"} kind={on.has(app) ? "secondary" : "primary"} fields={{ on: on.has(app) ? "" : "yes" }} />
							</Actions>
						}
					>
						<small>{ABOUT[app].does}</small>
					</Row>
				))}
		</Rows>,
	);
}

export function appsPages(web: Web): void {
	web.get("/", appsPage);
	onPost(web, "/apps/:app", async (c, form) => {
		const app = c.req.param("app") ?? "";
		if (!isApp(app)) throw new HttpError(404, "There is no such app");
		const on = textOf(form, "on") === "yes";
		await turn(c.env, app, on);
		return { to: "/", says: `${ABOUT[app].name} is ${on ? "on" : "off"}`, button: { label: "Undo", action: `/apps/${app}`, fields: { on: on ? "" : "yes" } } };
	});
}
