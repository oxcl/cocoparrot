// The contacts: the list, and the one that is open beside it.
import {
	Actions, Avatar, backTo, Button, Card, Empty, ListHead, Menu, PageHead, pathOf, PickGroup, PickItem, Prose, Row, Rows, Section, SelectionAction, SelectionBar, SelectionMenu, Split, textOf, textsOf, Toggle, IconTile, type HeadProps, type IconName,
} from "@coco/web-ui/pages";
import { normalize } from "@coco/items";
import { deleteContacts, listContacts, setStarred, titleOf, type Contact, type Entry } from "../contacts";
import { HttpError } from "../lib";
import { onPost, show, uid, type Ctx, type Web } from "./view";

const withQuery = (path: string, params: Record<string, string>) => {
	const query = new URLSearchParams(Object.entries(params).filter(([, v]) => v)).toString();
	return query ? `${path}?${query}` : path;
};
const listAt = (q: string, more: Record<string, string> = {}) => withQuery("/", { q, ...more });
const contactAt = (id: string, q: string, more: Record<string, string> = {}) => withQuery(`/contacts/${id}`, { q, ...more });

const digits = (s: string) => normalize(s).replace(/\D/g, "");

/** The contacts a search leaves: every word is in the name, the company, the notes or an address, or in a number however it is written. */
export function found(all: Contact[], q: string): Contact[] {
	const words = normalize(q).split(/\s+/).filter(Boolean);
	if (!words.length) return all;
	const number = /^[\d\s()+./-]+$/.test(normalize(q)) ? digits(q) : "";
	return all.filter((c) => {
		if (number && c.phones.some((p) => digits(p.value).includes(number.replace(/^0+/, "") || number))) return true;
		const text = normalize([c.name, c.company, c.notes, ...c.emails.map((e) => e.value)].join(" "));
		return words.every((w) => text.includes(w));
	});
}

/** Under the starred ones, everyone by the first letter of what they are called. */
export function grouped(contacts: Contact[]): { title: string; contacts: Contact[] }[] {
	const groups = new Map<string, Contact[]>();
	const put = (title: string, c: Contact) => groups.set(title, [...(groups.get(title) ?? []), c]);
	for (const c of contacts) if (c.starred) put("Starred", c);
	for (const c of contacts) {
		if (c.starred) continue;
		const first = [...normalize(titleOf(c))][0] ?? "";
		put(/\p{L}/u.test(first) ? first.toUpperCase() : "#", c);
	}
	return [...groups].map(([title, list]) => ({ title, contacts: list }));
}

const Star = ({ c }: { c: Contact }) => <Toggle action={`/contacts/${c.id}/star`} icon="star" name={`Star ${titleOf(c)}`} on={c.starred} fields={(on) => ({ starred: on ? "1" : "" })} />;

const ContactItem = ({ c, href, ticked, open }: { c: Contact; href: string; ticked: boolean; open?: "page" | "beside" }) => (
	<PickItem id={c.id} href={href} title={titleOf(c)} start={<Star c={c} />} about={titleOf(c)} ticked={ticked} open={open}>
		{c.company && c.company !== titleOf(c) && <span>{c.company}</span>}
		{c.phones.map((p) => p.value !== titleOf(c) && <span class="muted">{p.value}</span>)}
	</PickItem>
);

async function contactsPage(c: Ctx, id?: string): Promise<Response> {
	const all = await listContacts(c.env, uid(c));
	const q = (c.req.query("q") ?? "").trim().slice(0, 100);
	const open = id === undefined ? undefined : all.find((x) => x.id === id);
	if (id !== undefined && !open) throw new HttpError(404, "There is no such contact.");
	const groups = grouped(found(all, q));
	const shown = open ?? groups[0]?.contacts[0];
	const ticked = c.req.query("all") !== undefined;
	const here = (more?: Record<string, string>) => (open ? contactAt(open.id, q, more) : listAt(q, more));
	const list = (
		<>
			<ListHead title="Contacts" level={open ? 2 : 1} />
			{!all.length && (
				<Empty
					action={
						<Button kind="primary" href="/contacts/new" icon="plus">
							Add contact
						</Button>
					}
				>
					Nobody here yet. Sign in to the app on your phone and its contacts come here, or add someone.
				</Empty>
			)}
			{all.length > 0 && !groups.length && <Empty action={<Button href="/">Show everyone</Button>}>Nobody here matches “{q}”.</Empty>}
			{groups.map((g) => (
				<PickGroup title={g.title} level={open ? 3 : 2}>
					{g.contacts.map((x) => (
						<ContactItem c={x} href={contactAt(x.id, q)} ticked={ticked} open={x.id === shown?.id ? (open ? "page" : "beside") : undefined} />
					))}
				</PickGroup>
			))}
			{groups.length > 0 && (
				<SelectionBar action="/contacts/chosen" back={here()} all={here({ all: "1" })} clear={here()}>
					<SelectionAction icon="star" label="Star" name="do" value="star" />
					<SelectionAction icon="skip" label="Unstar" name="do" value="unstar" />
					<SelectionMenu icon="trash" label="Delete">
						<p>They go from your phone too. This can't be undone.</p>
						<Button kind="danger" name="do" value="delete">
							Delete the selected contacts
						</Button>
					</SelectionMenu>
				</SelectionBar>
			)}
		</>
	);
	return show(
		c,
		{ title: open ? titleOf(open) : "Contacts", path: pathOf(c), section: "home", head: false, full: true, main: !open, ...(!open && all.length > 0 && { search: { value: q } }) },
		<Split list={list} open={!!open}>
			{shown && <ContactView c={shown} level={open ? 1 : 2} back={{ href: listAt(q), label: "Contacts" }} />}
		</Split>,
	);
}

/** Numbers or addresses, each a link that calls or writes. */
const Ways = ({ title, icon, scheme, entries }: { title: string; icon: IconName; scheme: "tel" | "mailto"; entries: Entry[] }) =>
	entries.length ? (
		<Section title={title}>
			<Rows>
				{entries.map((e) => (
					<Row href={`${scheme}:${encodeURIComponent(e.value).replaceAll("%40", "@").replaceAll("%2B", "+")}`} lead={<IconTile name={icon} size="s" />} title={e.value}>
						{e.label && <small>{e.label}</small>}
					</Row>
				))}
			</Rows>
		</Section>
	) : null;

function ContactView({ c, level, back }: { c: Contact; level: 1 | 2; back: HeadProps["back"] }) {
	const title = titleOf(c);
	return (
		<>
			<PageHead title={title} level={level} back={back} lead={<Avatar name={title} words={2} size="l" />} about={c.company !== title && c.company}>
				<Actions>
					<Star c={c} />
					<Button href={`/contacts/${c.id}/edit`} icon="edit">
						Edit
					</Button>
					<Menu label="Delete" icon="trash">
						<form method="post" action={`/contacts/${c.id}/delete`}>
							<p>Delete {title}? They go from your phone too. This can't be undone.</p>
							<Button kind="danger">Delete for good</Button>
						</form>
					</Menu>
				</Actions>
			</PageHead>
			<Ways title="Phone" icon="call" scheme="tel" entries={c.phones} />
			<Ways title="Email" icon="mail" scheme="mailto" entries={c.emails} />
			{c.notes && (
				<Section title="Notes">
					<Card class="pad">
						<Prose>{c.notes}</Prose>
					</Card>
				</Section>
			)}
		</>
	);
}

const count = (n: number) => (n === 1 ? "1 contact" : `${n} contacts`);

export function contactPages(web: Web): void {
	web.get("/", (c) => contactsPage(c));
	web.get("/contacts/:id", (c) => contactsPage(c, c.req.param("id")));

	onPost(web, "/contacts/chosen", async (c, form) => {
		const ids = textsOf(form, "ids");
		const what = textOf(form, "do");
		if (!ids.length) throw new HttpError(400, "Nobody is selected");
		const back = backTo(form.get("back"), "/");
		if (what === "delete") {
			const says = `Deleted ${count(await deleteContacts(c.env, uid(c), ids))}`;
			// The open one may be among them.
			return { to: back.startsWith("/contacts/") ? "/" : back, says };
		}
		if (what !== "star" && what !== "unstar") throw new HttpError(400, "Choose what to do");
		const n = await setStarred(c.env, uid(c), ids, what === "star");
		return { to: back, says: what === "star" ? `Starred ${count(n)}` : `Removed the star of ${count(n)}` };
	});

	onPost(web, "/contacts/:id/star", async (c, form) => {
		const on = form.get("starred") === "1";
		if (!(await setStarred(c.env, uid(c), [c.req.param("id")!], on))) throw new HttpError(404, "There is no such contact.");
		return { to: backTo(form.get("back"), "/"), says: on ? "Starred" : "No longer starred" };
	});

	onPost(web, "/contacts/:id/delete", async (c) => {
		if (!(await deleteContacts(c.env, uid(c), [c.req.param("id")!]))) throw new HttpError(404, "There is no such contact.");
		return { to: "/", says: "Deleted" };
	});
}
