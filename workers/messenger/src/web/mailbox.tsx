import {
	AiButton,
	Dialog,
	EmptyState,
	Field,
	FilterBar,
	filterParams,
	hasFilters,
	Icon,
	IconButton,
	ListRow,
	NO_FILTERS,
	Panes,
	Pill,
	Time,
	today,
	type IconName,
} from "@coco/web-ui";
import { Hono, type Context } from "hono";
import type { Child } from "hono/jsx";
import type { View } from "../core";
import { ApiError, conversations, listLines, saveDraft, send, setConversationFlag, setState, thread, TRASH_DAYS, views, type Conversation } from "../core";
import { MAX_PICTURES, uploadPicture, type Attachment } from "../attachments";
import { canAnswer } from "../lib";
import { aiValues, pageOf, runAiSearch, streamOf } from "./ai";
import { AppPage, requireLogin, type WebEnv } from "./layout";
import { convHref, convPath, listHref, listParams, listRef, query, timeZone, wire, type ListRef } from "./list";

/** The conversation list beside an open conversation, and the messages themselves. */
export const mailbox = new Hono<WebEnv>();

/** Views the agentic search can't look through (it never sees spam or deleted messages, and drafts aren't messages). */
const NO_AI = new Set(["drafts", "spam", "trash"]);

/** The filter chips of the list, with the phone lines as the app's containers. */
function Filters({ list, tz, lines, contacts }: { list: ListRef; tz: string; lines: View[]; contacts: string[] }) {
	const open = lines.find((v) => v.id === list.view);
	const at = (view: string) => listHref({ view, q: list.q, filters: list.filters });
	return (
		<FilterBar
			filters={list.filters}
			href={(filters) => listHref({ view: list.view, q: list.q, filters })}
			action={`/v/${encodeURIComponent(list.view)}`}
			keep={list.q ? { q: list.q } : {}}
			contacts={contacts}
			today={today(tz)}
			container={
				lines.length > 1
					? {
							title: "Phone line",
							label: open?.name ?? "Line",
							clear: open ? at("all") : undefined,
							options: [{ label: "All lines", href: at("all"), active: !open }, ...lines.map((v) => ({ label: v.name, href: at(v.id), active: v.id === list.view }))],
						}
					: undefined
			}
		/>
	);
}

/** A page of the list, with `detail` (the open conversation) beside it; `ai` stands in the list's place. */
async function ListPage(props: {
	c: Context<WebEnv>;
	list: ListRef;
	title?: string;
	open?: { lineId: number; addressKey: string };
	/** `line`: whether to say which phone line it is on, for someone with more than one. */
	detail?: (line: boolean) => Child;
	dialog?: Child;
	ai?: Child;
}) {
	const { c, list: ref, open, ai } = props;
	const tz = timeZone(c);
	const [list, { groups }] = await Promise.all([
		conversations(c.env, c.var.p, { view: ref.view, q: wire(ref, tz), tz, before: ref.before ? Number(ref.before) : undefined }),
		views(c.env, c.var.p),
	]);
	const all = groups.flatMap((g) => g.views);
	const lines = all.filter((v) => v.line);
	const manyLines = lines.length > 1;
	const view = all.find((v) => v.id === ref.view);
	const name = view?.name ?? "Messages";
	const count = view?.unread ?? view?.count;
	const searching = !!ref.q || hasFilters(ref.filters);
	const action = `/v/${encodeURIComponent(ref.view)}`;
	const askAi = !!c.env.AI && !!ref.q.trim() && !ref.before && !NO_AI.has(ref.view);
	return (
		<AppPage
			c={c}
			title={props.title ?? name}
			groups={groups}
			active={ref.view}
			search={{ action, placeholder: `Search in ${name}`, value: ref.q, keep: filterParams(ref.filters) }}
			dialog={props.dialog}
		>
			<Panes
				open={props.detail ? "detail" : "list"}
				list={
					<div id="list" class="list">
						{ref.view !== "drafts" && <Filters list={ref} tz={tz} lines={lines} contacts={list.items.map((r) => r.address)} />}
						<div id="results" class="list" data-user={String(c.var.identity.userId)} data-list={listHref({ ...ref, ai: false, before: undefined })} data-live={ai ? undefined : true}>
							{ai ?? (
								<>
									<div class="list-title">
										<h1>{ref.q ? `“${ref.q}” in ${name}` : name}</h1>
										{!!count && !searching && <span class="count">{view?.unread ? `${count} unread` : count}</span>}
										{searching && <a href={action}>Clear search</a>}
									</div>
									{ref.view === "trash" && <p class="muted small">Messages in the trash are deleted for good after {TRASH_DAYS} days.</p>}
									{list.items.length === 0 ? (
										<div class="empty">
											<p>{searching ? "Nothing found." : "Nothing here."}</p>
											{askAi && <AiButton action="/search/agent" values={aiValues(ref)} primary />}
										</div>
									) : (
										askAi && <AiButton action="/search/agent" values={aiValues(ref)} />
									)}
									{list.items.length > 0 && (
										<div class="block">
											{list.items.map((r) => (
												<ConversationRow r={r} list={ref} line={manyLines} selected={open?.lineId === r.lineId && open.addressKey === r.addressKey} />
											))}
										</div>
									)}
									{list.hasMore && list.next !== null && (
										<div class="more">
											<a class="btn" href={listHref({ ...ref, before: String(list.next) })}>
												Older conversations
											</a>
										</div>
									)}
								</>
							)}
						</div>
					</div>
				}
				detail={props.detail?.(manyLines) ?? <EmptyState>Choose a conversation to read it here.</EmptyState>}
			/>
		</AppPage>
	);
}

function ConversationRow({ r, list, line, selected }: { r: Conversation; list: ListRef; line: boolean; selected: boolean }) {
	const drafts = list.view === "drafts";
	return (
		<ListRow
			href={drafts ? `/compose${query({ line: String(r.lineId), to: r.address, body: r.draft ?? "", view: "drafts" })}` : convHref(r, list)}
			name={r.address}
			time={r.lastDate}
			unread={r.unread}
			selected={selected}
			text={
				r.draft && !drafts ? (
					<>
						<span class="error">Draft: </span>
						{r.draft}
					</>
				) : (
					<Snippet r={r} />
				)
			}
			meta={
				((line && r.line) || r.pinned || r.starred) && (
					<>
						{r.pinned && <Mark icon="pin" label="Pinned" />}
						{r.starred && <Mark icon="star" label="Starred" />}
						{line && r.line && <Pill>{r.line}</Pill>}
					</>
				)
			}
		/>
	);
}

/** The last message, and of one's own whether it went out. */
function Snippet({ r }: { r: Conversation }) {
	if (r.status === "failed")
		return (
			<span class="error">
				<Mark icon="alert" label="Not sent" line /> Not sent: {r.snippet}
			</span>
		);
	return (
		<>
			{r.status === "sending" && <Mark icon="clock" label="Sending" line />}
			{r.status === "sent" && <Mark icon="check" label="Sent" line />}
			{r.fromMe && r.status && " You: "}
			{r.snippet}
		</>
	);
}

const Mark = ({ icon, label, line }: { icon: IconName; label: string; line?: boolean }) => (
	<span title={label} role="img" aria-label={label}>
		<Icon name={icon} filled={!line} />
	</span>
);

mailbox.get("/", (c) => c.redirect("/v/inbox"));

const pageList = (c: Context<WebEnv>, view?: string) => listRef(new URL(c.req.url).searchParams, view);

mailbox.get("/v/:view", requireLogin, async (c) => c.html(<ListPage c={c} list={pageList(c, c.req.param("view"))} />));

/** A POST, so that a reload or a prefetch never spends money on the AI. */
mailbox.post("/search/agent", requireLogin, async (c) => {
	const form = new URLSearchParams(Object.entries(await c.req.parseBody()).filter((e): e is [string, string] => typeof e[1] === "string"));
	const list = listRef(form);
	const run = await runAiSearch(c, list, timeZone(c));
	if (c.req.header("accept") === "application/x-ndjson") return streamOf(run, list);
	return pageOf(run, list, (slot) => c.html(<ListPage c={c} list={list} ai={slot} />));
});

// ---------- One conversation ----------

mailbox.get("/c/:line/:key", requireLogin, async (c) => {
	const lineId = Number(c.req.param("line"));
	const key = c.req.param("key");
	const list = pageList(c);
	const trash = list.view === "trash";
	let t = await thread(c.env, c.var.p, lineId, key, { trash });
	// Opening a conversation in the browser means this user has seen it.
	if (t.conversation.unread > 0 && !trash) {
		await setState(c.env, c.executionCtx, c.var.p, lineId, key, { read: true });
		t = await thread(c.env, c.var.p, lineId, key, { trash });
	}
	return c.html(<ListPage c={c} list={list} title={t.conversation.address} open={t.conversation} detail={(line) => <Conversation t={t} list={list} line={line} />} />);
});

function Conversation({ t, list, line }: { t: Awaited<ReturnType<typeof thread>>; list: ListRef; line: boolean }) {
	const conv = t.conversation;
	const spam = t.messages.some((m) => m.spam);
	const trash = list.view === "trash";
	const back = query({ view: list.view, ...listParams(list) });
	const action = (kind: "state" | "flag", field: string, value: boolean, icon: IconName, label: string, on = false) => (
		<form method="post" action={`${convPath(conv)}/${kind}${back}`}>
			<input type="hidden" name={kind === "state" ? "field" : "flag"} value={field} />
			<input type="hidden" name="value" value={value ? "1" : "0"} />
			<IconButton icon={icon} label={label} filled={on} />
		</form>
	);
	return (
		<>
			<header class="subject">
				<div class="subject-main">
					<a class="icon-btn" href={listHref(list)} data-close aria-label="Back to the list" title="Back to the list">
						<Icon name="back" />
					</a>
					<div>
						<h1 dir="auto">{conv.address}</h1>
						<div class="muted small" id="line" data-live>
							{[line && conv.line, !conv.lineOnline && "phone offline"].filter(Boolean).join(" · ")}
						</div>
					</div>
				</div>
				<div class="actions">
					{action("state", "read", false, "unread", "Mark unread")}
					{action("state", "starred", !conv.starred, "star", conv.starred ? "Unstar" : "Star", conv.starred)}
					{action("state", "pinned", !conv.pinned, "pin", conv.pinned ? "Unpin" : "Pin", conv.pinned)}
					{conv.archived ? action("state", "archived", false, "unarchive", "Move to inbox") : action("state", "archived", true, "archive", "Archive")}
					{conv.canOrganize && (spam ? action("flag", "spam", false, "inbox", "Not spam") : action("flag", "spam", true, "spam", "Report spam"))}
					{conv.canOrganize && (trash ? action("flag", "trashed", false, "restore", "Restore") : action("flag", "trashed", true, "trash", "Delete"))}
				</div>
			</header>
			<div class="thread-scroll" data-scroll-end>
				<div class="thread" id="thread" data-live>
					{t.messages.length === 0 && t.pending.length === 0 && <p class="empty">No messages.</p>}
					{t.messages.map((m) => (
						<div class={`msg ${m.fromMe ? "out" : "in"}${m.status === "failed" ? " failed" : ""}`}>
							{m.sender && !m.fromMe && <div class="muted small">{m.sender}</div>}
							<Content body={m.body} files={m.attachments} named />
							<footer class={m.status === "failed" ? "error" : undefined}>
								{m.status === "failed" && "Not sent · "}
								<Time ms={m.date} />
							</footer>
						</div>
					))}
					{t.pending.map((o) => (
						<div class={`msg out ${o.status === "failed" ? "failed" : "waiting"}`}>
							<Content body={o.body} files={o.attachments} />
							<footer class={o.status === "failed" ? "error" : undefined}>
								{o.status === "failed" ? `Failed: ${o.error ?? "unknown error"}` : `${o.status}…`}
							</footer>
						</div>
					))}
				</div>
			</div>
			{!canAnswer(conv.address) ? (
				<p class="composer muted">{conv.address} is a sender name, not a phone number, so it can't get replies.</p>
			) : conv.canSend ? (
				<form method="post" action={`/send${back}`} class="composer" enctype="multipart/form-data">
					<input type="hidden" name="line" value={String(conv.lineId)} />
					<input type="hidden" name="to" value={conv.address} />
					<textarea
						class="input"
						name="body"
						rows={conv.lineOnline ? 1 : 2}
						aria-label="Message"
						placeholder={conv.lineOnline ? "Message" : "Message (this phone is offline; it sends when it's back)"}
						dir="auto"
					>
						{conv.draft ?? ""}
					</textarea>
					<Pictures />
					<SendButtons />
				</form>
			) : (
				<p class="composer muted">You can read this line but not send from it.</p>
			)}
		</>
	);
}

/** A message's pictures and other files above its text. `named`: the text's first line says what they are, for where only text fits. */
function Content({ body, files = [], named }: { body: string; files?: Attachment[]; named?: boolean }) {
	const text = named && files.length ? body.split("\n").slice(1).join("\n") : body;
	return (
		<>
			{files.map((a) => (
				<File a={a} />
			))}
			{text && <div dir="auto">{text}</div>}
		</>
	);
}

const KINDS: [RegExp, string][] = [
	[/^image\//, "Picture"],
	[/^video\//, "Video"],
	[/^audio\/|^application\/ogg$/, "Audio"],
	[/vcard$/, "Contact"],
];

function File({ a }: { a: Attachment }) {
	const kind = KINDS.find(([type]) => type.test(a.type))?.[1] ?? "File";
	const href = `/api/v1/attachments/${a.id}`;
	if (a.state !== "stored") return <div class="muted small">{a.state === "waiting" ? `${kind}: still coming from the phone…` : `${kind}: only on the phone`}</div>;
	return /^image\/(jpeg|png|gif|webp)$/.test(a.type) ? (
		<a href={href} target="_blank" rel="noopener">
			<img class="picture" src={href} alt={kind} loading="lazy" />
		</a>
	) : (
		<a href={href} download>
			{kind}
		</a>
	);
}

const Pictures = () => (
	<label class="btn files">
		<Icon name="attach" />
		<output>Pictures</output>
		<input class="sr-only" type="file" name="pictures" multiple accept="image/jpeg,image/png,image/webp,image/gif" aria-label="Pictures" />
	</label>
);

/** Send comes first: Enter in the number field presses the first button of the form. */
const SendButtons = () => (
	<>
		<button class="btn primary" name="action" value="send">
			<Icon name="send" />
			Send
		</button>
		<button class="btn" name="action" value="draft">
			Save draft
		</button>
	</>
);

mailbox.post("/c/:line/:key/state", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	const field = String(form.field);
	const value = form.value === "1";
	const conv = { lineId: Number(c.req.param("line")), addressKey: c.req.param("key") };
	if (!["read", "starred", "archived", "pinned"].includes(field)) throw new ApiError(400, "Bad field");
	await setState(c.env, c.executionCtx, c.var.p, conv.lineId, conv.addressKey, { [field]: value });
	const list = pageList(c);
	// Marking unread or archiving takes you back to the list (staying would mark it read again).
	return c.redirect((field === "read" && !value) || (field === "archived" && value) ? listHref(list) : convHref(conv, list));
});

/** Spam and trash move the conversation out of the list it was opened from, so this goes back to that list. */
mailbox.post("/c/:line/:key/flag", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	const flag = form.flag === "spam" ? "spam" : "trashed";
	await setConversationFlag(c.env, c.executionCtx, c.var.p, Number(c.req.param("line")), c.req.param("key"), flag, form.value === "1");
	return c.redirect(listHref(pageList(c)));
});

// ---------- Compose and send ----------

mailbox.get("/compose", requireLogin, async (c) => {
	const lines = (await listLines(c.env, c.var.p)).filter((l) => l.perms.send);
	const line = Number(c.req.query("line")) || lines.find((l) => l.online)?.id;
	const to = c.req.query("to");
	const list: ListRef = { view: c.req.query("view") || "inbox", q: "", filters: NO_FILTERS };
	const form = (
		<form method="post" action="/send" class="stack" enctype="multipart/form-data">
			<Field label="From">
				<select class="input" name="line" required>
					{lines.map((l) => (
						<option value={String(l.id)} selected={l.id === line}>
							{l.name} · {l.deviceName}
							{l.online ? "" : " (offline)"}
						</option>
					))}
				</select>
			</Field>
			<Field label="To">
				<input class="input" name="to" placeholder="Phone number, or several with commas" value={to} required autofocus={!to} />
			</Field>
			<Field label="Message">
				<textarea class="input" name="body" rows={5} dir="auto" autofocus={!!to}>
					{c.req.query("body") ?? ""}
				</textarea>
			</Field>
			<div>
				<Pictures />
			</div>
			<div class="actions">
				<SendButtons />
			</div>
		</form>
	);
	return c.html(
		<ListPage
			c={c}
			list={list}
			title="New message"
			dialog={
				<Dialog title="New message" closeHref={listHref(list)}>
					{lines.length === 0 ? <p class="muted">You don't have permission to send from any line.</p> : form}
				</Dialog>
			}
		/>,
	);
});

/** Queue a message for the phone that owns the line (woken by a push), or save it as a draft. */
mailbox.post("/send", requireLogin, async (c) => {
	if (Number(c.req.header("content-length")) > 30 * 1024 * 1024) throw new ApiError(413, "Those pictures are too large together. Send fewer at once.");
	const form = await c.req.parseBody({ all: true });
	const input = { line: Number(form.line) || undefined, to: String(form.to ?? ""), body: String(form.body ?? "") };
	if (form.action === "draft") {
		await saveDraft(c.env, c.executionCtx, c.var.p, input);
		return c.redirect("/v/drafts");
	}
	const files = [form.pictures].flat().filter((f): f is globalThis.File => typeof f === "object" && f.size > 0);
	if (files.length > MAX_PICTURES) throw new ApiError(400, `At most ${MAX_PICTURES} pictures in one message`);
	const attachments: string[] = [];
	for (const f of files) attachments.push((await uploadPicture(c.env, c.var.p, new Uint8Array(await f.arrayBuffer()))).id);
	const r = await send(c.env, c.executionCtx, c.var.p, { ...input, attachments });
	const [lineId, ...key] = r.conversation.split(":");
	return c.redirect(convHref({ lineId: Number(lineId), addressKey: key.join(":") }, pageList(c)));
});
