// Adding and editing a contact. "Add another" sends the form too, and it is drawn again with everything that was typed, so
// all of it works without a script. Emptying a number removes it.
import { Area, Beside, Button, Choice, Form, FormEnd, Group, Line, lineOf, Options, ShowAgain, textOf } from "@coco/web-ui/pages";
import { changeContact, createContact, getContact, MAX, parseContact, titleOf, type Contact, type ContactInput, type Entry } from "../contacts";
import { onPost, show, uid, type Ctx, type Web } from "./view";

const LISTS = {
	phone: { title: "Phone", one: "Number", labels: ["Mobile", "Home", "Work", "Main", "Other"], more: "Add another number" },
	email: { title: "Email", one: "Address", labels: ["Home", "Work", "Other"], more: "Add another address" },
} as const;
type List = keyof typeof LISTS;

function rowsIn(form: FormData, list: List): number {
	let n = 0;
	while (n < MAX.entries && form.has(`${list}${n}`)) n++;
	return n;
}

const entriesIn = (form: FormData, list: List): Entry[] =>
	Array.from({ length: rowsIn(form, list) }, (_, i) => ({ value: lineOf(form, `${list}${i}`), label: lineOf(form, `${list}Label${i}`) })).filter((e) => e.value);

function contactIn(form: FormData): ContactInput {
	const ask = textOf(form, "do");
	if (ask === "phone" || ask === "email") {
		form.delete("do");
		form.set(`${ask}${rowsIn(form, ask)}`, "");
		throw new ShowAgain(form);
	}
	return parseContact({
		name: lineOf(form, "name"),
		company: lineOf(form, "company"),
		notes: textOf(form, "notes"),
		starred: form.get("starred") === "1",
		phones: entriesIn(form, "phone"),
		emails: entriesIn(form, "email"),
	});
}

function EntryFields({ list, entries, rows, action }: { list: List; entries: Entry[]; rows: number; action: string }) {
	const { title, one, labels, more } = LISTS[list];
	return (
		<Group title={title} id={list} about="Empty a field to remove it.">
			{Array.from({ length: rows }, (_, i) => {
				const label = entries[i]?.label || labels[0];
				// A label of the person's own, made on the phone, stays one of the answers.
				const answers = [...new Set([...labels, ...entries.map((e) => e.label).filter(Boolean)])];
				return (
					<Beside>
						<Line name={`${list}${i}`} label={one} value={entries[i]?.value} type={list === "phone" ? "tel" : "email"} maxlength={MAX.value} />
						<Choice name={`${list}Label${i}`} label="Label" value={label} options={answers.map((a) => [a, a] as const)} />
					</Beside>
				);
			})}
			{rows < MAX.entries && (
				<Button name="do" value={list} icon="plus" formaction={`${action}#${list}`} formnovalidate>
					{more}
				</Button>
			)}
		</Group>
	);
}

async function formPage(c: Ctx, contact?: Contact): Promise<Response> {
	const typed = c.get("typed")?.values;
	const action = contact ? `/contacts/${contact.id}/edit` : "/contacts/new";
	const back = contact ? { href: `/contacts/${contact.id}`, label: titleOf(contact) } : { href: "/", label: "Contacts" };
	const rows = (list: List, entries: Entry[]) => Math.max(1, typed ? rowsIn(typed, list) : entries.length);
	const [phones, emails] = [contact?.phones ?? [], contact?.emails ?? []];
	return show(
		c,
		{ title: contact ? "Edit contact" : "Add contact", path: action, section: "home", head: { back } },
		<Form action={action}>
			{/* Return in a field presses the first button of a form: that must be Save. */}
			<button class="unseen" tabindex={-1} aria-hidden="true"></button>
			<Group title="Contact">
				<Line name="name" label="Name" value={contact?.name} maxlength={MAX.name} wraps autofocus={!contact && !typed} />
				<Line name="company" label="Company" value={contact?.company} maxlength={MAX.company} wraps />
				<Options name="starred" label="Star" hideLabel many value={contact?.starred ? ["1"] : []} options={[{ id: "1", label: "Starred", meaning: "At the top of the contacts." }]} />
			</Group>
			<EntryFields list="phone" entries={phones} rows={rows("phone", phones)} action={action} />
			<EntryFields list="email" entries={emails} rows={rows("email", emails)} action={action} />
			<Group title="Notes">
				<Area name="notes" label="Notes" value={contact?.notes} rows={4} />
			</Group>
			<FormEnd save="Save" cancel={back.href} />
		</Form>,
	);
}

export function contactFormPages(web: Web): void {
	web.get("/contacts/new", (c) => formPage(c));
	onPost(
		web,
		"/contacts/new",
		async (c, form) => ({ to: `/contacts/${(await createContact(c.env, uid(c), contactIn(form))).id}`, says: "Added" }),
		(c) => formPage(c),
	);

	const edit = async (c: Ctx) => formPage(c, await getContact(c.env, uid(c), c.req.param("id")!));
	web.get("/contacts/:id/edit", edit);
	onPost(
		web,
		"/contacts/:id/edit",
		async (c, form) => {
			const contact = contactIn(form);
			return { to: `/contacts/${(await changeContact(c.env, uid(c), c.req.param("id")!, () => contact)).id}`, says: "Saved" };
		},
		edit,
	);
}
