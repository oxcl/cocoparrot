// An entry of the profile with its material, bullets and documents, and the pages where each is written.
import {
	Act, Actions, addressOf, Area, Away, backTo, Beside, Button, Callout, Card, Choice, Columns, Copyable, Facts, FileField, FileLink, Fold, Form, FormEnd, Group, IconTile, Line, LinkFields, linksOf, Marked, Meta, Options, Pill, Pills, Prose, Row, Rows, Section, textOf, textsOf, useRefused,
} from "@coco/web-ui/pages";
import type { Child } from "hono/jsx";
import { HttpError, newId, NO_FILES } from "../lib";
import { addBullet, deleteBullet, getBullet, updateBullet, type Bullet } from "../profile/bullets";
import { addDocument, deleteDocument, documentFile } from "../profile/documents";
import { addEntry, deleteEntry, getEntry, listEntries, updateEntry, withDetails, type Entry, type EntryDetails } from "../profile/entries";
import { dataFields, entryTitle, type EntryType } from "../profile/entry-data";
import { addMaterial, deleteMaterial, listMaterial, materialOf, updateMaterial, type Material } from "../profile/material";
import type { Fields } from "../target";
import type { KindLink } from "../validation";
import { bothDates } from "./dates";
import { MaterialText, OffCvPill, sourceFacts, When } from "./pieces";
import { profilePage } from "./profile";
import { onPost, show, type Ctx, type Web } from "./view";
import { CERTIFICATES, ENTRY_TYPES, entryFacts, IN_GENERAL, LINK_KINDS, materialAuthor, preview, PROJECT_STATUSES, sizeText, ON_CV } from "./words";

const entryPath = (id: string) => `/profile/entries/${id}`;
/** Where a piece of material is listed. */
const homeOf = (entryId: string | null) => (entryId ? entryPath(entryId) : "/profile");
const nameOf = (e: Entry) => entryTitle(e.type, e.data);

// ---------- Material ----------

export function MaterialSection({ title, material, entryId, about }: { title: string; material: Material[]; entryId: string | null; about: string }) {
	const action = entryId ? `${entryPath(entryId)}/material` : "/profile/material";
	return (
		<Section title={title} id="material" count={material.length || undefined}>
			{!material.length && <p class="muted">{about}</p>}
			{material.map((m) => (
				<Card class="pad">
					<Prose>{m.text}</Prose>
					<Meta>
						{m.addedBy === "owner" ? <Pill icon="edit">{materialAuthor(m)}</Pill> : <Pill tone="blue" icon="robot">{materialAuthor(m)}</Pill>}
						<span class="muted">
							<When at={m.createdAt} />
						</span>
					</Meta>
					<Facts facts={sourceFacts(m)} />
					<Actions>
						<Button href={`/profile/material/${m.id}`} icon="edit">
							Change
						</Button>
						<Act action={`/profile/material/${m.id}/delete`} label="Delete" icon="trash" />
					</Actions>
				</Card>
			))}
			<Fold label="Add material" icon="plus" button open={useRefused(action)}>
				<Form action={action} card>
					<input type="hidden" name="id" value={newId()} />
					<Area
						name="text"
						label="What happened"
						hint="Anything true about it: what you did, how, for whom, with what result. It doesn't have to be well written: it is what your CV is written from."
						rows={10}
						required
					/>
					<Button kind="primary" icon="check">
						Save the material
					</Button>
				</Form>
			</Fold>
		</Section>
	);
}

async function getMaterial(c: Ctx): Promise<Material> {
	const [m] = await materialOf(c.env, [c.req.param("id")!]);
	if (!m) throw new HttpError(404, "No such material");
	return m;
}

async function materialPage(c: Ctx): Promise<Response> {
	const [m, entries] = await Promise.all([getMaterial(c), listEntries(c.env, c.var.owner)]);
	const path = `/profile/material/${m.id}`;
	const entry = entries.find((e) => e.id === m.entryId);
	return show(
		c,
		{
			title: "Material",
			path,
			section: "profile",
			head: {
				back: { href: homeOf(m.entryId), label: entry ? nameOf(entry) : "Profile" },
				about: (
					<>
						{materialAuthor(m)}, <When at={m.createdAt} />
					</>
				),
			},
		},
		<Form action={path} card>
			<Facts facts={sourceFacts(m)} />
			<Area name="text" label="What happened" value={m.text} rows={12} required />
			<Options name="entryId" label="It is about" value={[m.entryId ?? ""]} options={[{ id: "", label: IN_GENERAL }, ...entries.map((e) => ({ id: e.id, label: nameOf(e) }))]} />
			<FormEnd save="Save the material" cancel={homeOf(m.entryId)} />
		</Form>,
	);
}

// ---------- Bullets ----------

const BulletFields = ({ b }: { b?: Bullet }) => (
	<>
		<Area name="text" label="The line" hint={MARKS} value={b?.text} rows={3} required marks />
		<Beside>
			<Line name="skills" label="Skills it shows" value={b?.skills.join(", ")} hint="Separated by commas" />
			<Line name="angle" label="Angle" value={b?.angle} hint="What it brings out, like leadership or performance" maxlength={300} />
		</Beside>
	</>
);
const readBullet = (form: FormData) => ({ text: textOf(form, "text"), skills: textOf(form, "skills").split(","), angle: textOf(form, "angle") });

function Bullets({ e, general }: { e: EntryDetails; general: Material[] }) {
	const action = `${entryPath(e.id)}/bullets`;
	return (
		<Section title="Bullets" id="bullets" count={e.bullets.length || undefined}>
			{e.bullets.length ? (
				<Rows>
					{e.bullets.map((b) => (
						<Row title={<Marked>{b.text}</Marked>}>
							<Pills>
								{b.author === "owner" ? <Pill tone="green">Written by you</Pill> : <Pill tone="yellow">Drafted by AI, not in your words yet</Pill>}
								{b.skills.map((s) => (
									<Pill>{s}</Pill>
								))}
							</Pills>
							{b.angle && <div>Angle: {b.angle}</div>}
							<Actions>
								<Button href={`/profile/bullets/${b.id}`} icon="edit">
									{b.author === "owner" ? "Change" : "Rewrite"}
								</Button>
								<Act action={`/profile/bullets/${b.id}/delete`} label="Delete" icon="trash" />
							</Actions>
						</Row>
					))}
				</Rows>
			) : (
				<p class="muted">No lines for a CV yet.</p>
			)}
			<Fold label="Add a line" icon="plus" button open={useRefused(action)}>
				<Form action={action} card>
					<input type="hidden" name="id" value={newId()} />
					<p class="muted">One line about {nameOf(e)} for a CV, in your own words.</p>
					<BulletFields />
					{e.material.length + general.length > 0 && (
						<Fold label="What it rests on">
							<Options name="sources" label="Material" hideLabel value={[]} many ticks options={[...e.material, ...general].map((m) => ({ id: m.id, label: preview(m.text) }))} />
						</Fold>
					)}
					<Button kind="primary" icon="check">
						Save the line
					</Button>
				</Form>
			</Fold>
		</Section>
	);
}

async function bulletPage(c: Ctx): Promise<Response> {
	const b = await getBullet(c.env, c.req.param("id")!);
	const [entry, sources] = await Promise.all([getEntry(c.env, c.var.owner, b.entryId), materialOf(c.env, b.sources)]);
	const path = `/profile/bullets/${b.id}`;
	return show(
		c,
		{ title: "Bullet", path, section: "profile", head: { back: { href: entryPath(b.entryId), label: nameOf(entry) }, about: "One line for a CV" } },
		<>
			{b.author === "ai" && (
				<Callout tone="yellow" icon="edit">
					Only text in your words goes on a CV. Rewrite it and it becomes yours.
				</Callout>
			)}
			<Form action={path} card>
				<BulletFields b={b} />
				<FormEnd save="Save the line" cancel={entryPath(b.entryId)} />
			</Form>
			{b.draft && (
				<Section title="The draft you rewrote">
					<Copyable text={b.draft} />
				</Section>
			)}
			{sources.length > 0 && (
				<Section title="What it rests on">
					{sources.map((m) => (
						<MaterialText m={m} />
					))}
				</Section>
			)}
		</>,
	);
}

// ---------- Documents ----------

function Documents({ e, files }: { e: EntryDetails; files: boolean }) {
	const action = `${entryPath(e.id)}/documents`;
	return (
		<Section title="Documents" id="documents" count={e.documents.length || undefined}>
			{e.documents.map((d) => (
				<FileLink
					href={`/profile/documents/${d.id}`}
					name={d.name}
					about={
						<>
							{sizeText(d.size)}, added <When at={d.createdAt} />
						</>
					}
					end={<Act action={`/profile/documents/${d.id}/delete`} label="Delete" icon="trash" />}
				/>
			))}
			{files && !e.documents.length && <p class="muted">Certificates, letters and the like, up to 20 MB each. An assistant never gets the files.</p>}
			{!files && <p class="muted">{NO_FILES}.</p>}
			{files && <Fold label="Add a document" icon="plus" button open={useRefused(action)}>
				<Form action={action} files card>
					<input type="hidden" name="id" value={newId()} />
					<FileField name="file" label="The file" hint="At most 20 MB" />
					<Button kind="primary" icon="check">
						Add it
					</Button>
				</Form>
			</Fold>}
		</Section>
	);
}

// ---------- The entry itself ----------

export const MARKS = "Select words to mark them on your website. A CV shows them plain.";
const Summary = ({ d }: { d: Fields }) => <Area name="summary" label="A few sentences about it" value={d.summary as string} hint={`Above the lines, on CVs and your website. ${MARKS}`} rows={4} marks />;
const Logo = ({ d }: { d: Fields }) => <Line name="logo" label="Logo for your website" value={d.logo as string} inputmode="url" placeholder="https://" hint="The address of a picture that anyone can open" />;

const Work = ({ d }: { d: Fields }) => (
	<>
		<Line name="organization" label="Organization" value={d.organization as string} maxlength={200} required />
		<Line name="title" label="Title" value={d.title as string} maxlength={200} />
		<Line name="about" label="What the organization is" value={d.about as string} hint="A few words, like “LED display maker”" maxlength={200} />
		<Beside>
			<Line name="start" label="From" type="month" value={d.start as string} placeholder="2024-03" pattern="\d{4}-\d{2}" />
			<Line name="end" label="Until" type="month" value={d.end as string} hint="Empty means now" placeholder="2026-09" pattern="\d{4}-\d{2}" />
			<Line name="weeklyHours" label="Hours a week" value={d.weeklyHours?.toString()} inputmode="decimal" />
		</Beside>
		<Line name="location" label="Place" value={d.location as string} maxlength={200} />
		<Summary d={d} />
		<Logo d={d} />
		<Area name="reference" label="Who can be asked" value={d.reference as string} hint="They are never on a CV, and an assistant never sees them." rows={3} />
	</>
);

const FIELDS: Record<EntryType, (d: Fields) => Child> = {
	job: (d) => <Work d={d} />,
	volunteer: (d) => <Work d={d} />,
	project: (d) => (
		<>
			<Line name="title" label="Title" value={d.title as string} maxlength={200} required />
			<Choice name="status" label="Status" value={d.status as string} options={[["", "Not said"], ...PROJECT_STATUSES]} />
			<Summary d={d} />
			<Line name="note" label="A short note" value={d.note as string} hint="Beside the title, like “~16 stars”" maxlength={200} />
			<Line name="tags" label="Technologies" value={(d.tags as string[] | undefined)?.join(", ")} hint="Separated by commas, in the order they are shown" />
			<LinkFields value={(d.links as KindLink[] | undefined) ?? []} kinds={LINK_KINDS} />
			<Logo d={d} />
			<Area name="users" label="Who uses it" value={d.users as string} hint="Never on a CV." rows={3} />
		</>
	),
	education: (d) => (
		<>
			<Line name="degree" label="Degree" value={d.degree as string} maxlength={200} required />
			<Line name="field" label="Field" value={d.field as string} maxlength={200} />
			<Line name="school" label="School" value={d.school as string} maxlength={200} />
			<Beside>
				<Line name="start" label="From" value={d.start as string} placeholder="2018-10" hint="Year and month, or only the year" />
				<Line name="end" label="Until" value={d.end as string} placeholder="2021-06" />
			</Beside>
			<Line name="location" label="Place" value={d.location as string} maxlength={200} />
			<Area name="coursework" label="Coursework" value={(d.coursework as string[] | undefined)?.join("\n")} hint="One on a line" rows={4} />
			<Area name="notes" label="Notes" value={d.notes as string} hint="Shown with it, like “finished while working full-time”" rows={2} marks />
			<Logo d={d} />
			<Choice name="certificate" label="Certificate" value={d.certificate as string} options={[["", "Not said"], ...CERTIFICATES]} />
		</>
	),
	writing: (d) => (
		<>
			<Line name="title" label="Title" value={d.title as string} maxlength={200} required />
			<Line name="link" label="Link" value={d.link as string} inputmode="url" placeholder="https://" />
			<Line name="date" label="Date" type="date" value={d.date as string} hint={d.date ? bothDates(d.date as string) : undefined} />
			<Logo d={d} />
		</>
	),
};


/** The data of an entry as the API takes it: numbers as numbers, addresses whole. What isn't one is refused there, by name. */
function dataIn(type: EntryType, form: FormData): Fields {
	const read = (name: string) => {
		if (name === "links") return linksOf(form);
		const typed = textOf(form, name).trim();
		if (name === "tags") return typed.split(",");
		if (name === "coursework") return typed.split("\n");
		if (name === "weeklyHours") return typed && (Number.isNaN(Number(typed.replace(",", "."))) ? typed : Number(typed.replace(",", ".")));
		return name === "link" || name === "logo" ? addressOf(typed) : typed;
	};
	return Object.fromEntries(dataFields(type).map((name) => [name, read(name)]));
}

const EntryFields = ({ type, e }: { type: EntryType; e?: Entry }) => (
	<>
		<Group title="The facts" about="What CVs and forms are filled in with.">
			{FIELDS[type](e?.data ?? {})}
		</Group>
		<Group title="On CVs">
			<Options name="onCv" label="On CVs" hideLabel value={(e?.onCv ?? true) ? ["yes"] : []} options={[{ id: "yes", ...ON_CV }]} many />
		</Group>
	</>
);

function typeOf(v: unknown): (typeof ENTRY_TYPES)[number] {
	const type = ENTRY_TYPES.find((t) => t.id === v);
	if (!type) throw new HttpError(404, "There is no such kind of entry");
	return type;
}

async function newPage(c: Ctx): Promise<Response> {
	const type = typeOf(c.get("typed")?.values.get("type") ?? c.req.query("type"));
	return show(
		c,
		{ title: `New: ${type.one.toLowerCase()}`, path: `/profile/entries/new?type=${type.id}`, section: "profile", head: { back: { href: "/profile", label: "Profile" }, lead: <IconTile name={type.icon} tone={type.tone} /> } },
		<Form action="/profile/entries/new">
			<input type="hidden" name="id" value={newId()} />
			<input type="hidden" name="type" value={type.id} />
			<EntryFields type={type.id} />
			<FormEnd save="Save" cancel="/profile" />
		</Form>,
	);
}

async function editPage(c: Ctx): Promise<Response> {
	const e = await getEntry(c.env, c.var.owner, c.req.param("id")!);
	return show(
		c,
		{ title: "Change the facts", path: `${entryPath(e.id)}/edit`, section: "profile", head: { back: { href: entryPath(e.id), label: nameOf(e) } } },
		<Form action={`${entryPath(e.id)}/edit`}>
			<EntryFields type={e.type} e={e} />
			<FormEnd save="Save" cancel={entryPath(e.id)} />
		</Form>,
	);
}

async function entryPage(c: Ctx): Promise<Response> {
	const { env, var: v } = c;
	const [e, general] = await Promise.all([getEntry(env, v.owner, c.req.param("id")!).then((x) => withDetails(env, v.owner, x)), listMaterial(env, null)]);
	const { reference, links, link, summary, notes, coursework } = e.data as { reference?: string; summary?: string; notes?: string; coursework?: string[]; links?: { label: string; url: string }[]; link?: string };
	const type = typeOf(e.type);
	const lines = entryFacts(e);
	return show(
		c,
		{
			title: nameOf(e),
			path: entryPath(e.id),
			section: "profile",
			head: {
				back: { href: "/profile", label: "Profile" },
				lead: <IconTile name={type.icon} tone={type.tone} size="l" />,
				about: lines.map((f) => <div>{f}</div>),
				actions: (
					<>
						<Button href={`${entryPath(e.id)}/edit`} icon="edit">
							Change
						</Button>
						<Act action={`${entryPath(e.id)}/delete`} label="Delete" kind="danger" icon="trash" />
					</>
				),
			},
		},
		<Columns
			aside={
				<>
					<Section title="About it">
						<Card class="pad">
							{e.onCv ? (
								<p class="muted">It can be on the CVs you send.</p>
							) : (
								<>
									<Pills>
										<OffCvPill />
									</Pills>
									<p class="muted">It never goes on a CV you send. An assistant still reads it.</p>
								</>
							)}
							{(summary || notes) && <Prose><Marked>{[summary, notes].filter(Boolean).join("\n\n")}</Marked></Prose>}
							{coursework && <p>Coursework: {coursework.join(", ")}</p>}
							<Facts
								long
								facts={[
									...(link ? [{ label: "Link", value: <Away href={link} />, icon: "link" as const }] : []),
									...(links ?? []).map((l) => ({ label: l.label || "Link", value: <Away href={l.url} />, icon: "link" as const })),
									...(reference
										? [
												{
													label: "Who can be asked",
													value: (
														<>
															{reference}
															<small>An assistant never sees this person.</small>
														</>
													),
													icon: "user" as const,
												},
											]
										: []),
								]}
							/>
						</Card>
					</Section>
					<Documents e={e} files={!!c.env.FILES} />
				</>
			}
		>
			<Bullets e={e} general={general} />
			<MaterialSection title="Material" material={e.material} entryId={e.id} about="Nothing yet. Write what you did there: your CV is written from it." />
		</Columns>,
	);
}

export function entryPages(web: Web): void {
	const id = (c: Ctx) => c.req.param("id")!;

	web.get("/profile/entries/new", newPage);
	onPost(
		web,
		"/profile/entries/new",
		async (c, form) => {
			const type = typeOf(form.get("type")).id;
			const { value } = await addEntry(c.env, c.var.owner, { id: textOf(form, "id"), type, onCv: textOf(form, "onCv") === "yes", data: dataIn(type, form) }, null);
			return { to: entryPath(value.id), says: "Added" };
		},
		newPage,
	);
	web.get("/profile/entries/:id", entryPage);
	web.get("/profile/entries/:id/edit", editPage);
	onPost(
		web,
		"/profile/entries/:id/edit",
		async (c, form) => {
			const { type } = await getEntry(c.env, c.var.owner, id(c));
			await updateEntry(c.env, c.var.owner, id(c), { onCv: textOf(form, "onCv") === "yes", data: dataIn(type, form) }, null);
			return { to: entryPath(id(c)), says: "Saved" };
		},
		editPage,
	);
	onPost(web, "/profile/entries/:id/delete", async (c) => {
		await deleteEntry(c.env, c.var.owner, id(c), null);
		return { to: "/profile", says: "Deleted, with everything in it" };
	});

	const material = (entryId: (c: Ctx) => string | null) => async (c: Ctx, form: FormData) => {
		await addMaterial(c.env, c.var.owner, { id: textOf(form, "id"), entryId: entryId(c), text: textOf(form, "text") }, null);
		return { to: homeOf(entryId(c)), says: "Material saved" };
	};
	onPost(web, "/profile/material", material(() => null), profilePage);
	onPost(web, "/profile/entries/:id/material", material(id), entryPage);
	web.get("/profile/material/:id", materialPage);
	onPost(
		web,
		"/profile/material/:id",
		async (c, form) => {
			const m = await updateMaterial(c.env, c.var.owner, id(c), { text: textOf(form, "text"), entryId: textOf(form, "entryId") || null });
			return { to: homeOf(m.entryId), says: "Material saved" };
		},
		materialPage,
	);
	onPost(web, "/profile/material/:id/delete", async (c) => {
		const { entryId } = await getMaterial(c);
		await deleteMaterial(c.env, c.var.owner, id(c));
		return { to: homeOf(entryId), says: "Material deleted" };
	});

	onPost(
		web,
		"/profile/entries/:id/bullets",
		async (c, form) => {
			await addBullet(c.env, c.var.owner, { id: textOf(form, "id"), entryId: id(c), ...readBullet(form), sources: textsOf(form, "sources") }, null);
			return { to: entryPath(id(c)), says: "Line saved" };
		},
		entryPage,
	);
	web.get("/profile/bullets/:id", bulletPage);
	onPost(
		web,
		"/profile/bullets/:id",
		async (c, form) => {
			const b = await updateBullet(c.env, c.var.owner, id(c), readBullet(form), null);
			return { to: entryPath(b.entryId), says: "Line saved" };
		},
		bulletPage,
	);
	onPost(web, "/profile/bullets/:id/delete", async (c) => {
		const { entryId } = await getBullet(c.env, id(c));
		await deleteBullet(c.env, c.var.owner, id(c), null);
		return { to: entryPath(entryId), says: "Line deleted" };
	});

	onPost(
		web,
		"/profile/entries/:id/documents",
		async (c, form) => {
			const file = form.get("file");
			if (!(file instanceof File) || !file.name) throw new HttpError(400, "Choose a file");
			await addDocument(c.env, c.var.owner, id(c), { id: textOf(form, "id"), name: file.name, mime: file.type, bytes: () => file.arrayBuffer() });
			return { to: entryPath(id(c)), says: "Document added" };
		},
		entryPage,
	);
	web.get("/profile/documents/:id", (c) => documentFile(c.env, c.var.owner, id(c)));
	onPost(web, "/profile/documents/:id/delete", async (c, form) => {
		await deleteDocument(c.env, c.var.owner, id(c));
		return { to: backTo(form.get("back"), "/profile"), says: "Document deleted" };
	});
}
