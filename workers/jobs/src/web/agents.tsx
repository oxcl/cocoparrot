// Agents: making one (its key is shown once), what each may do, and locking one out.
import {
	Act, Actions, Button, Callout, Card, CardHead, Copyable, Fold, Form, FormEnd, Group, IconTile, Line, Options, Pill, Pills, readForm, Section, textOf, textsOf, Tiles, toneOf, type HeadProps,
} from "@coco/web-ui/pages";
import { createAgent, listAgents, revokeAgent, updateAgent, type AgentInfo } from "../agents";
import { apiBase, ROUTES } from "../api";
import { mcpWithKey } from "../connect";
import { briefing } from "../guide";
import { HttpError } from "../lib";
import { When } from "./pieces";
import { onPost, show, ui, type Ctx, type Web } from "./view";
import { RIGHTS } from "./words";

const ABILITIES = ["Look for new jobs that fit what you want", "Say which ones suit you, and why", "Find out about the company and the people there", "Prepare your CV, a letter and the answers for the form"];

export const TO_AGENTS: HeadProps = { back: { href: "/control/agents", label: "Agents" } };
export const IN_CONTROL = { section: "control", part: "agents" };

const AgentCard = ({ a }: { a: AgentInfo }) => (
	<Card class="pad">
		<CardHead lead={<IconTile name="robot" tone={a.revokedAt ? "neutral" : toneOf(a.name)} />} title={a.name}>
			<div class="muted">{a.lastSeenAt ? <>Last seen <When at={a.lastSeenAt} /></> : "Never seen"}</div>
			<div class="muted">
				Made <When at={a.createdAt} />
			</div>
			{a.revokedAt && (
				<div class="muted">
					Revoked <When at={a.revokedAt} />
				</div>
			)}
		</CardHead>
		<Pills>
			{RIGHTS.filter((r) => a.rights.includes(r.id)).map((r) => (
				<Pill>{r.label}</Pill>
			))}
		</Pills>
		{!a.revokedAt && (
			<Actions>
				<Button href={`/control/agents/${a.id}`} icon="edit">
					Change
				</Button>
				<Button href={`/control/guide?agent=${a.id}`} icon="book">
					Its guide
				</Button>
			</Actions>
		)}
	</Card>
);

const Revoked = ({ agents }: { agents: readonly AgentInfo[] }) =>
	agents.length ? (
		<Section title="Revoked" count={agents.length}>
			<Tiles>
				{agents.map((a) => (
					<AgentCard a={a} />
				))}
			</Tiles>
		</Section>
	) : null;

/** What an assistant is good for, while there is none. The app says the same (AgentScreens.kt). */
const introPage = (c: Ctx, revoked: readonly AgentInfo[]): Promise<Response> =>
	show(
		c,
		{ title: "Assistants", path: "/control/agents", ...IN_CONTROL, head: { about: "Coco Jobs works without one. If you use Claude, ChatGPT or another assistant, you can let it work on your job hunt." } },
		<>
			<Card class="pad">
				<h3>What it can do</h3>
				<ul>
					{ABILITIES.map((a) => (
						<li>{a}</li>
					))}
				</ul>
				<p>It runs in your own Claude, ChatGPT or other account, and you choose what it may do. It can't send an application: that stays with you.</p>
				<p class="muted">Once one is connected, Coco Jobs also shows what it did, what it looks for and what it needs from you. When you remove the last one, all of that goes again.</p>
				<Actions>
					<Button href="/control/connect" kind="primary" icon="link">
						Connect an assistant
					</Button>
					<Button href="/control/agents/new" icon="lock">
						Use a key instead
					</Button>
				</Actions>
			</Card>
			<Revoked agents={revoked} />
		</>,
	);

async function agentsPage(c: Ctx): Promise<Response> {
	const agents = await listAgents(c.env);
	const revoked = agents.filter((a) => a.revokedAt);
	const live = agents.filter((a) => !a.revokedAt);
	if (!live.length) return introPage(c, revoked);
	const add = (
		<Actions>
			<Button href="/control/connect" icon="link">
				Connect through MCP
			</Button>
			<Button href="/control/agents/new" kind="primary" icon="plus">
				New agent with a key
			</Button>
		</Actions>
	);
	return show(
		c,
		{ title: "Agents", path: "/control/agents", ...IN_CONTROL, head: { about: "The assistants that work for you, each with a key of its own.", actions: add } },
		<>
			<Tiles>
				{live.map((a) => (
					<AgentCard a={a} />
				))}
			</Tiles>
			<Revoked agents={revoked} />
		</>,
	);
}

export const AgentFields = ({ a }: { a?: Pick<AgentInfo, "name" | "rights"> }) => (
	<>
		<Group title="Name" about="History says who did what by this name.">
			<Line name="name" label="Name" value={a?.name} maxlength={60} required />
		</Group>
		<Group title="What it may do" about="Every agent can read your searches, the jobs and your whole profile, except your files and who can be asked about you.">
			<Options name="rights" label="What it may do" hideLabel value={a?.rights ?? []} options={RIGHTS} many />
		</Group>
	</>
);
export const readAgent = (form: FormData) => ({ name: textOf(form, "name"), rights: textsOf(form, "rights") });

const newPage = (c: Ctx): Promise<Response> =>
	show(
		c,
		{ title: "New agent", path: "/control/agents/new", ...IN_CONTROL, head: TO_AGENTS },
		<Form action="/control/agents/new">
			<AgentFields />
			<FormEnd save="Make it" cancel="/control/agents" />
		</Form>,
	);

async function agentPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id")!;
	const a = (await listAgents(c.env)).find((x) => x.id === id && !x.revokedAt);
	if (!a) throw new HttpError(404, "No such agent");
	const path = `/control/agents/${id}`;
	return show(
		c,
		{ title: a.name, path, ...IN_CONTROL, head: { ...TO_AGENTS, lead: <IconTile name="robot" tone={toneOf(a.name)} /> } },
		<>
			<Form action={path}>
				<AgentFields a={a} />
				<FormEnd save="Save" cancel="/control/agents" />
			</Form>
			<Group title="Revoke" about="For when it is done, or its key got into the wrong hands.">
				<Fold label="Revoke this agent" icon="lock" button>
					<p>Its key stops working at once. This can't be undone; to let it work again, make a new agent and give it the new key.</p>
					<Act action={`${path}/revoke`} label={`Revoke ${a.name}`} kind="danger" />
				</Fold>
			</Group>
		</>,
	);
}

export function agentPages(web: Web): void {
	web.get("/control/agents", agentsPage);
	web.get("/control/agents/new", newPage);

	// The key is on the answer to the form itself: it is nowhere else, neither in an address nor in a cookie.
	web.post("/control/agents/new", async (c) => {
		const values = await readForm(c);
		try {
			const { agent, key } = await createAgent(c.env, c.var.owner, readAgent(values));
			const message = await briefing(c.env, agent, key, ROUTES, apiBase(c.env.BASE_URL));
			return show(
				c,
				{ title: agent.name, path: "/control/agents", ...IN_CONTROL, head: { ...TO_AGENTS, lead: <IconTile name="robot" tone={toneOf(agent.name)} /> } },
				<>
					<Callout tone="yellow" icon="lock" title="This is the only time you see its key.">
						Copy the message below and give it to your assistant. It has the key, and explains Coco Jobs and what this key may do.
					</Callout>
					<Section title="The key alone">
						<Copyable text={key} />
					</Section>
					<Section title="The message for your assistant">
						<Copyable text={message} />
					</Section>
					<Section title="Or as an MCP server with this key">
						<Copyable text={mcpWithKey(c.env.BASE_URL, key)} />
					</Section>
				</>,
			);
		} catch (err) {
			if (!(err instanceof HttpError)) throw err;
			c.set("typed", { action: c.req.path, values, error: err.message, status: err.status, placed: false });
			return newPage(c);
		}
	});

	web.get("/control/agents/:id", agentPage);
	onPost(
		web,
		"/control/agents/:id",
		async (c, form) => {
			await updateAgent(c.env, c.var.owner, c.req.param("id")!, readAgent(form));
			return { to: "/control/agents", says: "Saved" };
		},
		agentPage,
	);
	onPost(web, "/control/agents/:id/revoke", async (c) => {
		await revokeAgent(c.env, c.var.owner, c.req.param("id")!);
		return { to: "/control/agents", says: "Revoked. Its key doesn't work any more." };
	});
}
