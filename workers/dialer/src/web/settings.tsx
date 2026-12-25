import { Actions, Button, Group, LogoutForm } from "@coco/web-ui/pages";
import { show, type Web } from "./view";

export function settingsPages(web: Web): void {
	web.get("/settings", (c) =>
		show(
			c,
			{ title: "Settings", path: "/settings", section: "settings" },
			<>
				<Group title="Your phone" about="Sign in there with the same account, and the phone's contacts and these are kept the same.">
					<p>What you change here reaches the phone when the app is opened, and every hour or so while it isn't.</p>
				</Group>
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
		),
	);
}
