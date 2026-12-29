// An item of Today: a card that says what is needed, and opens in place into everything needed to do it.
import { Act, Actions, Area, Avatar, Away, Button, Card, Copyable, Facts, FileLink, Fold, Form, hostOf, IconTile, isWebAddress, OpenCard, Pill, Prose, Row, Rows, Section, useRefused, type IconName, type Tone } from "@coco/web-ui/pages";
import type { Child } from "hono/jsx";
import type { Contact } from "../companies";
import type { Material } from "../profile/material";
import type { Later, Mail } from "../jobs/application";
import type { FormField } from "../jobs/form";
import type { Item } from "../today/read";
import { bothDates } from "./dates";
import { MaterialText, When } from "./pieces";
import type { Job } from "../jobs/view";
import { jobFacts, jobTitle, researchParts } from "./words";

const KINDS: Record<Item["type"], { label: string; tone: Tone; icon: IconName }> = {
	rewrite: { label: "Rewrite", tone: "yellow", icon: "edit" },
	answer: { label: "Answer", tone: "blue", icon: "speech" },
	submit: { label: "Submit", tone: "green", icon: "send" },
	message: { label: "Message", tone: "blue", icon: "mail" },
	followup: { label: "Follow up", tone: "yellow", icon: "clock" },
	prepare: { label: "Prepare", tone: "green", icon: "users" },
	reply: { label: "Reply", tone: "green", icon: "mail" },
	rejected: { label: "Rejected", tone: "red", icon: "close" },
	confirmed: { label: "Received", tone: "green", icon: "inbox" },
	interview: { label: "Interview", tone: "green", icon: "calendar" },
	quiet: { label: "Quiet agent", tone: "yellow", icon: "robot" },
	deadline: { label: "Deadline", tone: "yellow", icon: "hourglass" },
	offer: { label: "Offer", tone: "green", icon: "check" },
	failed: { label: "Failed", tone: "red", icon: "alert" },
};

/** People at a company, each with what to know before writing to them. */
export const Contacts = ({ contacts }: { contacts: readonly (Omit<Contact, "id"> & { href?: string })[] }) => (
	<Rows>
		{contacts.map((c) => (
			<Row lead={<Avatar name={c.name} words={2} />} title={c.href ? <a href={c.href}>{c.name}</a> : c.name}>
				<div>{c.role}</div>
				<Facts
					long
					facts={[
						...(c.facts ? [{ label: "About them", value: c.facts }] : []),
						...(c.matching ? [{ label: "What you have in common", value: c.matching }] : []),
						...(c.link ? [{ label: "Where to find them", value: isWebAddress(c.link) ? <Away href={c.link} /> : c.link }] : []),
					]}
				/>
			</Row>
		))}
	</Rows>
);

export const FormAnswers = ({ answers }: { answers: readonly { question: string; text: string; note?: string }[] }) => (
	<>
		{answers.map((a) => (
			<>
				<h4>{a.question}</h4>
				<Copyable text={a.text} />
				{a.note && <p class="muted">{a.note}</p>}
			</>
		))}
	</>
);

/** The cover letter, to copy into a form; or the text of a mail. */
export const Letter = ({ text, title = "Cover letter" }: { text: string; title?: string }) => (
	<>
		<h3>{title}</h3>
		<Copyable text={text} />
		<p class="muted">{text.length} characters</p>
	</>
);

export const CvLink = ({ jobId, about }: { jobId: string; about?: Child }) => <FileLink href={`/jobs/${jobId}/cv.pdf`} name="Open the CV (PDF)" about={about} tone="red" away end={<Button href={`/jobs/${jobId}/cv.pdf?save`} icon="download">Download</Button>} />;

/** Opens the mail in the owner's mail app. A link can't attach the CV. */
export const mailLink = ({ to, subject }: Mail, text: string) => `mailto:${encodeURIComponent(to).replace("%40", "@")}?subject=${encodeURIComponent(subject)}&body=${encodeURIComponent(text.replace(/\r?\n/g, "\r\n"))}`;

/** An application by mail: where it goes, its subject and its text. */
export const MailToSend = ({ mail, text }: { mail: Mail; text: string }) => (
	<>
		<h3>Send it to</h3>
		{mail.to ? <Copyable text={mail.to} /> : <p class="muted">The address wasn't found. Look in the ad.</p>}
		<h3>Subject</h3>
		<Copyable text={mail.subject} />
		<Letter text={text} title="The email" />
	</>
);

function Rewrite({ item }: { item: Item }) {
	const d = item.data as { kind: "bullet" | "answer"; draft: string; sources: Material[]; entry?: { id: string; title: string }; question?: string };
	const to = (action: string) => `/today/${item.id}/${action}`;
	return (
		<>
			{d.entry && (
				<p>
					For <a href={`/profile/entries/${d.entry.id}`}>{d.entry.title}</a>
				</p>
			)}
			<h3>The draft</h3>
			<Copyable text={d.draft} />
			{d.sources.length > 0 && <h3>What it rests on</h3>}
			{d.sources.map((m) => (
				<MaterialText m={m} />
			))}
			<Form action={to("rewrite")} back>
				<Area name="text" label="In your words" rows={d.kind === "answer" ? 10 : 3} required />
				<Button kind="primary" icon="check">
					Save my words
				</Button>
			</Form>
			<Actions>
				{d.kind === "answer" && <Act action={to("accept")} label="Accept it as it is" />}
				<Act action={to("drop")} label={d.kind === "answer" ? "Leave this answer out" : "Drop this line"} kind="danger" />
			</Actions>
		</>
	);
}

/** What to write to them: the draft and room for the owner's words, and once those are there, how to send them. */
function Message({ item }: { item: Item }) {
	const { draft, sources, reach, words, drafting } = item.data as { drafting: boolean; draft: string; sources: Material[]; reach: string; words: string };
	const own = (
		<Form action={`/today/${item.id}/write`} back>
			<Area name="text" label={words ? "Change it" : "In your words"} value={words} rows={6} required />
			<Button kind={words ? undefined : "primary"} icon="check">
				Save my words
			</Button>
		</Form>
	);
	return (
		<>
			{reach && <Facts facts={[{ label: "Write to them here", value: isWebAddress(reach) ? <Away href={reach} /> : <a href={`mailto:${reach}`}>{reach}</a>, icon: "send" }]} />}
			{words ? (
				<>
					<h3>Your message</h3>
					<Copyable text={words} />
					<p class="muted">{words.length} characters</p>
				</>
			) : draft ? (
				<>
					<h3>The draft</h3>
					<Prose>{draft}</Prose>
					{sources.length > 0 && <h3>What it rests on</h3>}
					{sources.map((m) => (
						<MaterialText m={m} />
					))}
				</>
			) : (
				drafting && <p class="muted">A message is drafted for you next. You can also write your own now.</p>
			)}
			{own}
		</>
	);
}

function Answer({ item }: { item: Item }) {
	return (
		<>
			<Form action={`/today/${item.id}/answer`} back>
				<Area name="text" label="Your answer" rows={6} required hint="It is kept in your profile where it belongs, so nobody asks again." />
				<Button kind="primary" icon="check">
					Save the answer
				</Button>
			</Form>
			<Actions>
				<Act action={`/today/${item.id}/dismiss`} label="Not needed" />
			</Actions>
		</>
	);
}

function Submit({ item }: { item: Item }) {
	const d = item.data as { url: string | null; details: { name: string; text: string }[]; pdf: object | null; pdfLater: Later | null; letter: string; mail: Mail | null; answers: { question: string; text: string }[]; left: FormField[]; formSeen: boolean; deadline: string | null };
	const id = item.job!.id;
	return (
		<>
			{d.deadline && <Facts facts={[{ label: "Apply until", value: bothDates(d.deadline), icon: "hourglass" }]} />}
			{d.pdf ? <CvLink jobId={id} about={d.mail ? "Download it and attach it to the email" : undefined} /> : d.pdfLater && <p class="muted">{d.pdfLater.says}</p>}
			{d.details.length > 0 && <h3>Your details</h3>}
			<FormAnswers answers={d.details.map((x) => ({ question: x.name, text: x.text }))} />
			{d.mail ? <MailToSend mail={d.mail} text={d.letter} /> : d.letter && <Letter text={d.letter} />}
			{d.answers.length > 0 && <h3>Answers for the form</h3>}
			<FormAnswers answers={d.answers} />
			{d.left.length > 0 && (
				<>
					<h3>Yours to answer in the form</h3>
					<ul>
						{d.left.map((f) => (
							<li>
								{f.question}
								<span class="muted">{f.required ? " (required)" : " (optional)"}</span>
							</li>
						))}
					</ul>
				</>
			)}
			{!d.formSeen && <p class="muted">Nobody has read this form yet, so it may ask for more.</p>}
			<Actions>
				{d.mail && (
					<Button href={mailLink(d.mail, d.letter)} icon="mail">
						Write it in your mail app
					</Button>
				)}
				{isWebAddress(d.url) && (
					<Button href={d.url} away icon="away">
						Open on {hostOf(d.url)}
					</Button>
				)}
				<Act action={`/jobs/${id}/submitted`} label={d.mail ? "I sent it" : "I submitted it"} kind="primary" icon="check" />
			</Actions>
		</>
	);
}

/** The briefing and the buttons of an item. */
function Body({ item }: { item: Item }): Child {
	const done = (label = "Done") => <Act action={`/today/${item.id}/done`} label={label} kind="primary" icon="check" />;
	const dismiss = <Act action={`/today/${item.id}/dismiss`} label="Not needed" />;
	const { contact, contacts = [], submittedAt, text } = item.data as { contact?: Contact; contacts?: Contact[]; submittedAt?: number; text?: string };
	switch (item.type) {
		case "rewrite":
			return <Rewrite item={item} />;
		case "answer":
			return <Answer item={item} />;
		case "submit":
			return <Submit item={item} />;
		case "message":
			return (
				<>
					<Contacts contacts={[contact!]} />
					<Message item={item} />
					<Actions>
						<Act action={`/today/${item.id}/done`} label="I wrote to them" kind={item.data.words ? "primary" : undefined} icon="check" />
						{dismiss}
					</Actions>
				</>
			);
		case "followup":
			return (
				<>
					<Facts facts={[{ label: "Submitted", value: <When at={submittedAt!} />, icon: "send" }]} />
					{contacts.length > 0 && <h3>Who to write to</h3>}
					{contacts.length > 0 && <Contacts contacts={contacts} />}
					<Actions>
						{done("I followed up")}
						<Act action={`/today/${item.id}/later`} label="Remind me in a week" />
						{dismiss}
					</Actions>
				</>
			);
		case "deadline": {
			const { url, deadline } = item.data as { url: string | null; deadline: string };
			return (
				<>
					<Facts facts={[{ label: "Apply until", value: bothDates(deadline), icon: "hourglass" }]} />
					<Actions>
						<Act action={`/jobs/${item.job!.id}/submitted`} label="I applied" kind="primary" icon="check" />
						{isWebAddress(url) && (
							<Button href={url} away icon="away">
								Open on {hostOf(url)}
							</Button>
						)}
						<Act action={`/today/${item.id}/dismiss`} label="I won't apply" />
					</Actions>
				</>
			);
		}
		case "offer":
			return (
				<>
					<p>
						All you know about the job is on <a href={`/jobs/${item.job!.id}`}>its page</a>. Either answer closes it.
					</p>
					<Actions>
						<Act action={`/today/${item.id}/accept`} label="I accepted" kind="primary" icon="check" />
						<Act action={`/today/${item.id}/decline`} label="I declined" />
					</Actions>
				</>
			);
		case "prepare":
			return (
				<>
					<p>
						Everything about the job, the company and its people, and what you sent, is on <a href={`/jobs/${item.job!.id}`}>the page of the job</a>.
					</p>
					<Actions>{done("I'm prepared")}</Actions>
				</>
			);
		default:
			return (
				<>
					{/* Without a reason the text is in the summary already. */}
					{text && item.why && <Prose>{text}</Prose>}
					<Actions>
						{item.type === "failed" && <Act action={`/today/${item.id}/retry`} label="Try again" kind="primary" icon="retry" />}
						<Act action={`/today/${item.id}/done`} label="Got it" />
					</Actions>
				</>
			);
	}
}

/** What is to do, each leading to its page. */
export const TaskRows = ({ items }: { items: readonly Item[] }) => (
	<Rows>
		{items.map((item) => {
			const kind = KINDS[item.type];
			return (
				<Row href={`/today/${item.id}`} lead={<IconTile name={kind.icon} tone={kind.tone} />} title={item.title} end={<Pill tone={kind.tone}>{kind.label}</Pill>}>
					{item.why && <div class="muted">{item.why}</div>}
					{item.job && (
						<div class="muted">
							{jobTitle(item.job)}
							{item.job.company && <div>{item.job.company}</div>}
						</div>
					)}
				</Row>
			);
		})}
	</Rows>
);

/** The facts of a job that are told without asking. */
const MAIN_FACTS = ["Location", "Salary", "Apply until"];

/** What one has to know before doing something for a job: who they are, what the job is and why it fits. */
export function Brief({ job }: { job: Job }) {
	const company = job.research ? researchParts(job.research) : [];
	const facts = jobFacts(job);
	const main = facts.filter((f) => MAIN_FACTS.includes(f.label));
	const more = [...facts.filter((f) => !main.includes(f)), ...company.slice(1)];
	return (
		<Section title={jobTitle(job)}>
			<Card class="pad">
				<Facts long facts={[...(job.company ? [{ label: "Company", value: job.company }] : []), ...company.slice(0, 1), ...(job.verdictLine ? [{ label: "Why this job", value: job.verdictLine }] : []), ...main]} />
				{more.length > 0 && (
					<Fold label="Tell me more">
						<Facts long facts={more} />
					</Fold>
				)}
				{job.reasons.length > 0 && (
					<Fold label="For and against">
						<ul>
							{job.reasons.map((r) => (
								<li>{r}</li>
							))}
						</ul>
					</Fold>
				)}
				{job.posting && (
					<Fold label="The ad">
						<Prose>{job.posting}</Prose>
					</Fold>
				)}
				<p>
					<a href={`/jobs/${job.id}`}>Open the job</a>
				</p>
			</Card>
		</Section>
	);
}

/** Everything needed to do it, below its {@link Brief}. */
export const TaskBody = ({ item }: { item: Item }) => (
	<Section title={KINDS[item.type].label}>
		<Card class="pad">
			{item.why && <p class="muted">{item.why}</p>}
			<Body item={item} />
		</Card>
	</Section>
);

/** `job`: the card says which job it is about, where that isn't clear from the page. */
export function ItemCard({ item, job = true }: { item: Item; job?: boolean }) {
	const refused = [useRefused(`/today/${item.id}/rewrite`), useRefused(`/today/${item.id}/answer`)].some(Boolean);
	const text = item.data.text;
	const kind = KINDS[item.type];
	return (
		<OpenCard
			id={`item-${item.id}`}
			open={refused}
			lead={<IconTile name={kind.icon} tone={kind.tone} />}
			title={item.title}
			about={
				<>
					{(item.why || text) && <div class="muted">{item.why || String(text)}</div>}
					{job && item.job && (
						<div class="muted">
							{jobTitle(item.job)}
							{item.job.company && <div>{item.job.company}</div>}
						</div>
					)}
				</>
			}
			end={<Pill tone={kind.tone}>{kind.label}</Pill>}
		>
			{job && item.job && item.type !== "prepare" && (
				<p>
					<a href={`/jobs/${item.job.id}`}>Open the job</a>
				</p>
			)}
			<Body item={item} />
		</OpenCard>
	);
}
