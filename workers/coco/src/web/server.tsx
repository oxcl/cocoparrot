import { Actions, Button, Copyable, Facts, Group, LogoutForm } from "@coco/web-ui/pages";
import { addressOf } from "../env";
import { type Ctx, show, type Web } from "./view";

const HOW: Record<string, string> = { app: "The Coco Cloud app", script: "A script" };

async function serverPage(c: Ctx): Promise<Response> {
	const { VERSION, INSTALLED_BY, ADDRESS, JOBS_FILES } = c.env;
	return show(
		c,
		{ title: "Server", path: "/server", section: "server", head: { about: "Your own server, on your own Cloudflare account." } },
		<>
			<Group title="Your server" about="The apps on your phone ask for this address when you sign in without Coco Cloud.">
				<Copyable text={ADDRESS} />
				<Facts
					facts={[
						{ label: "Version", value: VERSION ?? "Not said" },
						...(INSTALLED_BY ? [{ label: "Kept up to date by", value: HOW[INSTALLED_BY] ?? INSTALLED_BY }] : []),
						{ label: "Files", value: JOBS_FILES ? "Kept in your Cloudflare storage" : "No place for them yet. Turn it on in the Coco Cloud app" },
					]}
				/>
			</Group>
			<Group title="Your account" about="Your password, two-step verification and where you are signed in.">
				<p>
					Signed in as <b>{c.get("identity").username}</b>
				</p>
				<Actions>
					<Button href={`${addressOf(c.env, "auth")}/`} away icon="away">
						Open Coco Auth
					</Button>
					<LogoutForm action="/logout" />
				</Actions>
			</Group>
		</>,
	);
}

export const serverPages = (web: Web): void => void web.get("/server", serverPage);
