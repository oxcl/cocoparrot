// Connecting an assistant to the MCP server: how it is done, and the page where the owner approves it (src/oauth.ts).
import { Button, Callout, Card, Copyable, Form, FormEnd, Options, readForm, Section, textOf } from "@coco/web-ui/pages";
import { createAgent, listAgents, renewKey } from "../agents";
import { connecting } from "../connect";
import { HttpError } from "../lib";
import { AUTHORIZE_PATH, makeCode, readAsked } from "../oauth";
import { AgentFields, IN_CONTROL, readAgent, TO_AGENTS } from "./agents";
import { show, type Ctx, type Web } from "./view";

function howPage(c: Ctx): Promise<Response> {
	const { address, ways } = connecting(c.env.BASE_URL);
	return show(
		c,
		{ title: "Connect through MCP", path: "/control/connect", ...IN_CONTROL, head: { ...TO_AGENTS, about: "For assistants that take an MCP server. They sign in here, so there is no key to copy, and they read the guide by themselves." } },
		<>
			<Section title="The address">
				<Copyable text={address} />
			</Section>
			{ways.map((w) => (
				<Section title={w.title}>
					<Card class="pad">
						{w.command && <Copyable text={w.command} />}
						<ol>
							{w.steps.map((s) => (
								<li>{s}</li>
							))}
						</ol>
					</Card>
				</Section>
			))}
		</>,
	);
}

/** Where the browser goes from here, in words that can't be made up by who asks. */
function placeOf(uri: string): string {
	const { protocol, hostname, host } = new URL(uri);
	if (protocol === "https:") return host;
	return protocol === "http:" ? `a program on this computer (${hostname})` : `the app that opens ${protocol} links`;
}

/** Sends the browser back. Not with a redirect: browsers refuse one to another site after a form (form-action). */
async function goBack(c: Ctx, to: string, title: string, says: string): Promise<Response> {
	const res = await show(
		c,
		{ title, path: "/control/agents", ...IN_CONTROL, head: { about: says } },
		<Button href={to} kind="primary">
			Go back to {placeOf(to)}
		</Button>,
	);
	res.headers.set("Refresh", `0; url=${to}`);
	return res;
}

async function approvePage(c: Ctx): Promise<Response> {
	const asked = await readAsked(c.req.url, c.env.BASE_URL);
	if (asked.refused) return goBack(c, asked.back({ error: asked.refused }), "Not connected", "It asked in a way Coco Jobs doesn't know.");
	const { client } = asked;
	const { search } = new URL(c.req.url);
	const place = placeOf(asked.redirectUri);
	const live = (await listAgents(c.env)).filter((a) => !a.revokedAt);
	const no = asked.back({ error: "access_denied" });
	return show(
		c,
		{ title: "Connect an assistant", path: "/control/agents", ...IN_CONTROL },
		<>
			<Callout tone="yellow" icon="lock" title={`It calls itself “${client.name}” and gets access at: ${place}`}>
				Go on only if you started this there yourself just now. It will work for you as an agent, with what you allow here, until you revoke it.
			</Callout>
			<Form action={`${AUTHORIZE_PATH}${search}`}>
				<AgentFields a={{ name: client.name, rights: [] }} />
				<FormEnd save="Connect" cancel={no} />
			</Form>
			{live.length > 0 && (
				<Section title="Or as an agent you have">
					<Form action={`${AUTHORIZE_PATH}/again${search}`} card>
						<p class="muted">To connect it again. It keeps its name, rights and history, and gets a new key: whatever used the old one is locked out.</p>
						<Options name="agent" label="Agent" value={[]} options={live.map((a) => ({ id: a.id, label: a.name }))} />
						<FormEnd save="Connect as this agent" />
					</Form>
				</Section>
			)}
		</>,
	);
}

export function connectPages(web: Web): void {
	web.get("/control/connect", howPage);
	web.get(AUTHORIZE_PATH, approvePage);

	const approve = (path: string, keyFrom: (c: Ctx, form: FormData) => Promise<{ name: string; key: string }>) =>
		web.post(path, async (c) => {
			const values = await readForm(c);
			const asked = await readAsked(c.req.url, c.env.BASE_URL);
			if (asked.refused) return approvePage(c);
			try {
				const { name, key } = await keyFrom(c, values);
				return goBack(c, asked.back({ code: await makeCode(c.env, asked, key) }), "Connected", `It works for you as ${name} now. What it may do can be changed in Control, Agents.`);
			} catch (err) {
				if (!(err instanceof HttpError)) throw err;
				c.set("typed", { action: `${path}${new URL(c.req.url).search}`, values, error: err.message, status: err.status, placed: false });
				return approvePage(c);
			}
		});

	approve(AUTHORIZE_PATH, async (c, form) => {
		const { agent, key } = await createAgent(c.env, c.var.owner, readAgent(form));
		return { name: agent.name, key };
	});
	approve(`${AUTHORIZE_PATH}/again`, async (c, form) => {
		const id = textOf(form, "agent");
		if (!id) throw new HttpError(400, "Choose an agent");
		const { agent, key } = await renewKey(c.env, c.var.owner, id);
		return { name: agent.name, key };
	});
}
