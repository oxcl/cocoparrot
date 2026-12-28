// Ask Coco: the talk about all the jobs (src/chat).
import { Act, Area, Button, Card, Form, Prose, Rows, Row, Section, textOf } from "@coco/web-ui/pages";
import { ask, getChat, type Exchange } from "../chat/chat";
import { newId } from "../lib";
import { When } from "./pieces";
import { onPost, show, type Ctx, type Web } from "./view";
import { statusFor } from "./words";

const Said = ({ x, assisted }: { x: Exchange; assisted: boolean }) => (
	<Card class="pad">
		<div class="muted">
			You, <When at={x.createdAt} />
		</div>
		<Prose>{x.said}</Prose>
		<div class="muted">Coco</div>
		{x.reply === null ? <p class="muted">Coco is at it. Open the page again for the answer.</p> : <Prose>{x.reply}</Prose>}
		{(x.did.length > 0 || x.jobs.length > 0) && (
			<Rows>
				{x.did.map((a) => (
					<Row title={a.summary} end={a.canUndo && <Act action="/undo" fields={{ ids: String(a.id) }} label="Undo" icon="undo" />}>
						{a.undoneAt !== null && <span class="muted">Undone</span>}
					</Row>
				))}
				{x.jobs.map((j) => (
					<Row href={`/jobs/${j.id}`} title={j.title}>
						<span class="muted">{[j.company, statusFor(assisted, j.status).label].filter(Boolean).join(", ")}</span>
					</Row>
				))}
			</Rows>
		)}
	</Card>
);

async function chatPage(c: Ctx): Promise<Response> {
	const chat = await getChat(c.env, c.var.owner);
	return show(
		c,
		{ title: "Ask Coco", path: "/chat", section: "today", head: { back: { href: "/", label: "Today" }, about: "About your jobs and your profile. Coco can also change them." } },
		<>
			<Form action="/chat" card>
				<input type="hidden" name="id" value={newId()} />
				<Area name="text" label="Your message" hint="Like “What should I do next?” or “Skip every job that needs German”" rows={3} required />
				<Button kind="primary" icon="send">
					Send
				</Button>
			</Form>
			{chat.length > 0 && (
				<Section title="So far">
					{[...chat].reverse().map((x) => (
						<Said x={x} assisted={c.var.assisted} />
					))}
				</Section>
			)}
		</>,
	);
}

export function chatPages(web: Web): void {
	web.get("/chat", chatPage);
	onPost(
		web,
		"/chat",
		async (c, form) => {
			await ask(c.env, c.var.owner, { id: textOf(form, "id"), text: textOf(form, "text") });
			return { to: "/chat", says: "Answered" };
		},
		chatPage,
	);
}
