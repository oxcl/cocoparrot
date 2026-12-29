// Control: what the agents look for, what they read, the settings and the phones. (activity.tsx and agents.tsx are its bigger parts.)
import {
	Act, Actions, addressOf, Area, Button, Card, CardHead, Chips, Copyable, Fold, Form, FormEnd, Group, IconTile, Line, LogoutForm, Prose, Row, Rows, textOf, Tiles, type IconName, type Tone,
} from "@coco/web-ui/pages";
import type { Child } from "hono/jsx";
import { listActivity } from "../activity";
import { listAgents } from "../agents";
import { apiBase, ROUTES } from "../api";
import { HttpError, NO_FILES } from "../lib";
import { listDevices, removeDevice } from "../devices";
import { getGuide } from "../guide";
import { notify } from "../push";
import { getSearch } from "../search";
import { searchTitle } from "../searches";
import { getSettings, updateSettings } from "../settings";
import { getWebsiteHook, sendToWebsite, setWebsiteHook } from "../website";
import { When } from "./pieces";
import { onPost, show, type Ctx, type Web } from "./view";
import { byWhom, count, transportWords } from "./words";

/** One part of Control: what it is, and how it stands. */
const Part = ({ href, icon, tone, title, children }: { href: string; icon: IconName; tone: Tone; title: string; children: Child }) => (
	<Rows>
		<Row href={href} lead={<IconTile name={icon} tone={tone} />} title={title}>
			{children}
		</Row>
	</Rows>
);

async function controlPage(c: Ctx): Promise<Response> {
	if (!c.var.assisted) return c.redirect("/control/settings");
	const [{ activity }, agents, search] = await Promise.all([listActivity(c.env, c.var.owner, {}), listAgents(c.env), getSearch(c.env)]);
	const live = agents.filter((a) => !a.revokedAt);
	const on = search.searches.filter((s) => s.enabled);
	return show(
		c,
		{ title: "Control", path: "/control", section: "control", head: { about: "What the agents do, what they look for, and how Coco Jobs is set up." } },
		<>
			<Part href="/control/activity" icon="clock" tone="blue" title="Activity">
				{activity.slice(0, 3).map((a) => (
					<div>
						{byWhom(a.actor)}: {a.summary}
					</div>
				))}
				{!activity.length && <div>Everything you and the agents do is listed here, and most of it can be undone.</div>}
			</Part>
			<Tiles>
				<Part href="/control/search" icon="target" tone="red" title="Search">
					{on.map((s) => (
						<div>{searchTitle(s)}</div>
					))}
					{!on.length && <div>Add what the agents look for. Until then they don't look for new jobs.</div>}
				</Part>
				<Part href="/control/agents" icon="robot" tone="green" title="Agents">
					{live.map((a) => (
						<div>
							{a.name}: {a.lastSeenAt ? <>last seen <When at={a.lastSeenAt} /></> : "never seen"}
						</div>
					))}
					{!live.length && <div>None yet. Make one and give its key to the assistant that will work for you.</div>}
				</Part>
				<Part href="/control/guide" icon="book" tone="yellow" title="Guide">
					<div>What every agent reads before it starts, exactly as it reads it.</div>
				</Part>
				<Part href="/control/settings" icon="settings" tone="neutral" title="Settings">
					<div>Website, your words for agents, phones, notifications and your account.</div>
				</Part>
			</Tiles>
		</>,
	);
}

async function guidePage(c: Ctx): Promise<Response> {
	const agent = c.req.query("agent") || undefined;
	const [guide, agents] = await Promise.all([getGuide(c.env, c.var.owner, agent, ROUTES, apiBase(c.env.BASE_URL)), listAgents(c.env)]);
	const live = agents.filter((a) => !a.revokedAt);
	return show(
		c,
		{
			title: "Guide",
			path: "/control/guide",
			section: "control",
			part: "guide",
			head: {
				about: (
					<>
						What agents read before they start. It is made from the search, their rights and your words in the <a href="/control/settings">settings</a>.
					</>
				),
			},
		},
		<>
			{live.length > 0 && (
				<Chips
					label="As it is for"
					chips={[
						{ label: "An agent with every right", href: "/control/guide", current: !agent },
						...live.map((a) => ({ label: a.name, href: `/control/guide?agent=${a.id}`, current: a.id === agent })),
					]}
				/>
			)}
			<Card class="pad">
				<Prose code>{guide}</Prose>
			</Card>
		</>,
	);
}

const DOMAIN = "Each application, and each resume but the general one, then shows an address of its own, like jh-desk@example.com. Your mail has to accept every address there that begins with jh-. Empty: they all show the email in your basics.";

async function settingsPage(c: Ctx): Promise<Response> {
	const [settings, devices, hook] = await Promise.all([getSettings(c.env), listDevices(c.env), getWebsiteHook(c.env)]);
	return show(
		c,
		{ title: "Settings", path: "/control/settings", section: "control", part: "settings" },
		<>
			<Form action="/control/settings">
				<Group title={c.var.assisted ? "Your homepage and words" : "Your homepage"} about={c.var.assisted ? "The address goes on CVs. The words go at the end of the guide that every agent reads first." : "The address goes on CVs."}>
					<Line name="websiteUrl" label="Website" value={settings.websiteUrl} inputmode="url" placeholder="https://" />
					<Line name="mailDomain" label="Domain for an address per application" value={settings.mailDomain} placeholder="example.com" hint={DOMAIN} />
					{c.var.assisted && <Area name="guideText" label="Your words for agents" value={settings.guideText} rows={5} />}
					<FormEnd save="Save the settings" />
				</Group>
			</Form>
			{c.env.AI && (
				<Group title="Coco does the work" about="Coco reads every job that is saved, finds out about the company, and writes your resume, letter and messages, as soon as there is something to do. It uses the AI you chose in Coco Cloud. You go through it, put it in your words, and send it.">
					<p class="muted">{settings.cocoWorks ? "On." : c.var.assisted ? "Off: only your assistants do it." : "Off."}</p>
					<Act action={`/control/coco/${settings.cocoWorks ? "off" : "on"}`} label={settings.cocoWorks ? "Turn it off" : "Turn it on"} icon="robot" />
				</Group>
			)}
			<Group title="Keep your website up to date" about="Your website is sent your resumes whenever they change: the general one is its main page, and any other can be a page of its own. Each application that is ready or sent has a page too, which only who has its address finds. With it goes the company, the job's title and when you applied, for you alone: no page shows them. Each page shows its own email address; your phone, material and notes on jobs are never sent.">
				<Form action="/control/website-hook">
					<Line name="url" label="Where to send it" value={hook.url} inputmode="url" placeholder="https://" hint="The developer of the website gives you this address. Leave it empty to stop." />
					<FormEnd save="Save the address" />
				</Form>
				{hook.url && (
					<>
						<p class="muted">
							{hook.problem ? `Not sent: ${hook.problem}. It is tried again every 10 minutes.` : hook.sentAt ? <>Sent <When at={hook.sentAt} />. The website is up to date.</> : "Not sent yet. It goes out within 10 minutes."}
						</p>
						<Act action="/control/website-hook/send" label="Send now" icon="send" />
						<Fold label="The secret for the website" icon="lock">
							<p>The website checks with it that this comes from you. Give it only to the website.</p>
							<Copyable text={hook.secret} />
						</Fold>
					</>
				)}
			</Group>
			<Group title="Files" about="Documents on your profile, your photo, and the PDFs of the CVs an assistant makes for a job.">
				<p class="muted">{c.env.FILES ? "Your server keeps files, in Cloudflare's R2 storage. Making PDFs also needs Workers Paid." : `${NO_FILES}. Making PDFs also needs Workers Paid. Everything else works without.`}</p>
			</Group>
			<Group title="Phones" about="Where you are signed in to the app, and how each is notified. That is chosen on the phone itself, in its settings.">
				{devices.length ? (
					<>
						{devices.map((d) => {
							const how = transportWords(d.transport);
							return (
								<CardHead lead={<IconTile name="phone" tone={how.tone} />} title={d.name} end={<Act action={`/control/devices/${d.id}/remove`} label="Remove" icon="trash" />}>
									<div>{how.label}</div>
									<div class="muted">{how.meaning}</div>
									<div class="muted">
										Last seen <When at={d.lastSeenAt} />
									</div>
								</CardHead>
							);
						})}
						<Act action="/control/test-push" label="Send a test notification" icon="bell" />
					</>
				) : (
					<p class="muted">No phone is signed in to Coco Jobs yet.</p>
				)}
			</Group>
			<Group title="Your account" about="Your password, two-step verification and where you are signed in are the business of Coco Auth.">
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

export function controlPages(web: Web): void {
	web.get("/control", controlPage);

	web.get("/control/guide", guidePage);

	web.get("/control/settings", settingsPage);
	onPost(
		web,
		"/control/settings",
		async (c, form) => {
			await updateSettings(c.env, c.var.owner, { websiteUrl: addressOf(textOf(form, "websiteUrl")), mailDomain: textOf(form, "mailDomain"), ...(form.has("guideText") && { guideText: textOf(form, "guideText") }) });
			return { to: "/control/settings", says: "Settings saved" };
		},
		settingsPage,
	);
	for (const on of [true, false]) {
		onPost(web, `/control/coco/${on ? "on" : "off"}`, async (c) => {
			await updateSettings(c.env, c.var.owner, { cocoWorks: on });
			return { to: "/control/settings", says: on ? "Coco starts within a minute" : "Coco stops after what it is at now" };
		});
	}
	onPost(
		web,
		"/control/website-hook",
		async (c, form) => {
			const { url } = await setWebsiteHook(c.env, { url: addressOf(textOf(form, "url")) });
			return { to: "/control/settings", says: url ? "Saved. Give the website its secret, then send" : "Your website isn't told any more" };
		},
		settingsPage,
	);
	onPost(web, "/control/website-hook/send", async (c) => {
		const { problem } = await sendToWebsite(c.env);
		if (problem) throw new HttpError(502, `Not sent: ${problem}`);
		return { to: "/control/settings", says: "Sent to your website" };
	}, settingsPage);
	onPost(web, "/control/devices/:id/remove", async (c) => {
		await removeDevice(c.env, c.req.param("id")!);
		return { to: "/control/settings", says: "Phone removed and signed out" };
	});
	onPost(web, "/control/test-push", async (c) => {
		const devices = await notify(c.env, "test", "This is a test. Coco Jobs can reach this phone.");
		return { to: "/control/settings", says: devices ? `Sent to ${count(devices, "phone")}. One that is away gets it when it is back` : "No phone wants notifications" };
	});
}
