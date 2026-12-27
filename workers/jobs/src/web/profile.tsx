// The Profile tab: the basics, languages and introductions, the entries, and what is true about the owner in general.
import {
	Act, Actions, Area, Avatar, Away, Beside, Button, Card, CardHead, Choice, Columns, Facts, FileField, Fold, Form, FormEnd, Group, IconTile, Line, LinkFields, linksOf, Marked, Pill, Pills, Row, Rows, Section, textOf, useRefused, type Fact, type HeadProps,
} from "@coco/web-ui/pages";
import { listResumes } from "../cv/resumes";
import { HttpError, newId, NO_FILES } from "../lib";
import { getBasics, updateBasics, type Basics, type Intro, type Skill, type SkillGroup } from "../profile/basics";
import { entryTitle } from "../profile/entry-data";
import { addLanguage, deleteLanguage, updateLanguage, type Language } from "../profile/languages";
import { getProfile } from "../profile/overview";
import { PHOTO_MAX, photoFile, removePhoto, setPhoto } from "../profile/photo";
import { MARKS, MaterialSection } from "./entry";
import { resumeRows } from "./resume";
import { OffCvPill } from "./pieces";
import { onPost, show, type Ctx, type Web } from "./view";
import { count, ENTRY_TYPES, entryFacts, IN_GENERAL, LEVELS, newestFirst } from "./words";

const TO_PROFILE: HeadProps = { back: { href: "/profile", label: "Profile" } };

/** Who the owner is, as it goes on top of every CV. */
function BasicsCard({ b }: { b: Basics }) {
	const facts: Fact[] = (
		[
			["Email", b.email, "mail"],
			["Phone", b.phone, "call"],
			["Location", b.location, "place"],
			["Visa", b.visa, "id"],
			["Earliest start", b.earliestStart, "calendar"],
		] as const
	).flatMap(([label, value, icon]) => (value ? [{ label, value, icon }] : []));
	return (
		<Card class="pad">
			<CardHead
				level={2}
				lead={b.name ? <Avatar name={b.name} words={2} size="l" /> : <IconTile name="user" size="l" />}
				title={b.name || "Your name and how to reach you"}
				end={
					<Button href="/profile/basics" icon="edit">
						Change
					</Button>
				}
			>
				{!b.name && !facts.length && <div class="muted">Fill in what goes at the top of every CV.</div>}
			</CardHead>
			<Facts facts={[...facts, ...b.links.map((l) => ({ label: l.label || "Link", value: <Away href={l.url} />, icon: "link" as const }))]} />
		</Card>
	);
}

const LanguageForm = ({ action, l }: { action: string; l?: Language }) => (
	<Form action={action}>
		{!l && <input type="hidden" name="id" value={newId()} />}
		<Line name="language" label="Language" value={l?.language} maxlength={100} required />
		<Choice name="level" label="Level" value={l?.level} options={LEVELS} />
		<Button kind="primary" icon="check">
			Save
		</Button>
	</Form>
);

function Languages({ languages }: { languages: Language[] }) {
	return (
		<Section title="Languages">
			<Rows>
				{languages.map((l) => {
					const path = `/profile/languages/${l.id}`;
					return (
						<Fold
							label={<b>{l.language}</b>}
							end={<Pill tone="accent">{l.level === "native" ? "Native" : l.level}</Pill>}
							open={useRefused(path)}
						>
							<LanguageForm action={path} l={l} />
							<Actions>
								<Act action={`${path}/delete`} label={`Delete ${l.language}`} kind="danger" icon="trash" />
							</Actions>
						</Fold>
					);
				})}
				<Fold label="Add a language" icon="plus" open={useRefused("/profile/languages")}>
					<LanguageForm action="/profile/languages" />
				</Fold>
			</Rows>
		</Section>
	);
}

const Intros = ({ intros }: { intros: Intro[] }) => (
	<Section
		title="Introductions"
		action={
			<Button href="/profile/intros/new" icon="plus">
				Add
			</Button>
		}
	>
		{intros.map((i) => (
			<a class="card pad" href={`/profile/intros/${i.id}`}>
				<b>{i.label || "Introduction"}</b>
				<div class="prose muted"><Marked>{i.text}</Marked></div>
			</a>
		))}
		{!intros.length && <p class="muted">A few sentences about you for the top of a CV, in your own words. Write one for each kind of job.</p>}
	</Section>
);

const Skills = ({ groups }: { groups: SkillGroup[] }) => (
	<Section
		title="Skills"
		action={
			<Button href="/profile/skills/new" icon="plus">
				Add
			</Button>
		}
	>
		{groups.map((g) => (
			<a class="card pad" href={`/profile/skills/${g.id}`}>
				<b>{g.name}</b>
				<div class="muted">{g.items.map((s) => s.name).join(", ")}</div>
			</a>
		))}
		{!groups.length && <p class="muted">What you can do, in groups like “Languages” or “Databases”. Each resume picks from them.</p>}
	</Section>
);

export async function profilePage(c: Ctx): Promise<Response> {
	const profile = await getProfile(c.env, c.var.owner);
	if (!("general" in profile)) throw new HttpError(403, "Only the owner sees the whole profile");
	const { basics, general } = profile;
	const resumes = await listResumes(c.env);
	return show(
		c,
		{ title: "Profile", path: "/profile", section: "profile", head: { about: c.var.assisted ? "What is true about you. Agents make CVs and answers from it." : "What is true about you. Your resumes are made from it." } },
		<>
			<BasicsCard b={basics} />
			<Columns
				aside={
					<>
						{resumeRows(resumes)}
						<Skills groups={basics.skillGroups} />
						<Languages languages={basics.languages} />
						<Intros intros={basics.intros} />
					</>
				}
			>
				{ENTRY_TYPES.map((type) => {
					const entries = newestFirst(profile.entries.filter((e) => e.type === type.id));
					return (
						<Section
							title={type.many}
							action={
								<Button href={`/profile/entries/new?type=${type.id}`} icon="plus">
									Add
								</Button>
							}
						>
							{entries.length ? (
								<Rows>
									{entries.map((e) => {
										const n = "counts" in e ? e.counts : { material: 0, bullets: 0, documents: 0 };
										const holds = [n.material && `${n.material} material`, n.bullets && count(n.bullets, "bullet"), n.documents && count(n.documents, "document")].filter(Boolean);
										return (
											<Row href={`/profile/entries/${e.id}`} lead={<IconTile name={type.icon} tone={type.tone} />} title={entryTitle(e.type, e.data)}>
												{entryFacts(e).map((f) => (
													<div>{f}</div>
												))}
												{(holds.length > 0 || !e.onCv) && (
													<Pills>
														{!e.onCv && <OffCvPill />}
														{holds.map((h) => (
															<Pill>{h}</Pill>
														))}
													</Pills>
												)}
											</Row>
										);
									})}
								</Rows>
							) : (
								<p class="muted">Nothing here yet.</p>
							)}
						</Section>
					);
				})}
				<MaterialSection title={IN_GENERAL} material={general} entryId={null} about="Things about you that belong to no single entry. An assistant reads them too." />
			</Columns>
		</>,
	);
}

async function basicsPage(c: Ctx): Promise<Response> {
	const b = await getBasics(c.env);
	return show(
		c,
		{ title: "Basics", path: "/profile/basics", section: "profile", head: TO_PROFILE },
		<>
		<Form action="/profile/basics">
			<Group title="On every CV" about="Your name and how to reach you, at the top of the page.">
				<Line name="name" label="Name" value={b.name} maxlength={200} />
				<Beside>
					<Line name="email" label="Email" value={b.email} type="email" maxlength={200} />
					<Line name="phone" label="Phone" value={b.phone} type="tel" maxlength={60} />
				</Beside>
				<Line name="location" label="Location" value={b.location} maxlength={200} />
				<LinkFields value={b.links} />
			</Group>
			<Group title="For forms" about="What application forms ask for. It is never on a CV.">
				<Area name="visa" label="Visa" value={b.visa} rows={2} />
				<Line name="earliestStart" label="Earliest start" value={b.earliestStart} hint="In words, like “one month after signing”." maxlength={200} />
			</Group>
			<FormEnd save="Save the basics" cancel="/profile" />
		</Form>
		<Section title="Photo" id="photo">
			<Card class="pad">
				{b.photo && <img src={`/profile/photo?${b.photo.slice(0, 8)}`} alt="Your photo for CVs" width="144" />}
				<p class="muted">It goes on a CV only where you want one: tell Coco on a job, like “put my photo on CVs for jobs in Armenia”. It is never on your website.</p>
				{b.photo && <Act action="/profile/photo/delete" label="Take it away" icon="trash" />}
			</Card>
			{!c.env.FILES ? <p class="muted">{NO_FILES}.</p> : <Form action="/profile/photo" files card>
				<FileField name="file" label={b.photo ? "Another photo" : "Add a photo"} hint="A JPEG of at most 2 MB, upright, with your face in the upper half." />
				<Button kind="primary" icon="check">
					Use it
				</Button>
			</Form>}
		</Section>
		</>,
	);
}

const introOf = (b: Basics, id: string): Intro => {
	const intro = b.intros.find((i) => i.id === id);
	if (!intro) throw new HttpError(404, "No such introduction");
	return intro;
};

async function introPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id");
	const intro = id ? introOf(await getBasics(c.env), id) : undefined;
	const path = id ? `/profile/intros/${id}` : "/profile/intros/new";
	return show(
		c,
		{ title: intro ? "Introduction" : "New introduction", path, section: "profile", head: TO_PROFILE },
		<>
			<Form action={path} card>
				{!intro && <input type="hidden" name="id" value={newId()} />}
				<Line name="label" label="What it is for" value={intro?.label} hint="It is never on a CV." maxlength={100} />
				<Area name="text" label="A few sentences about you" hint={MARKS} value={intro?.text} rows={8} required marks />
				<FormEnd save="Save the introduction" cancel="/profile" />
			</Form>
			{intro && <Act action={`${path}/delete`} label="Delete this introduction" kind="danger" icon="trash" />}
		</>,
	);
}

const ICON = " | ";
/** Of a group as it is typed: "Next.js | nextdotjs", a skill on each line. */
const skillLines = (g?: SkillGroup) => g?.items.map((s) => [s.name, s.icon].filter(Boolean).join(ICON)).join("\n");

/**
 * The typed lines as skills. One that kept its name keeps its id. When as many lines are new as skills are gone, they were
 * renamed: they keep the ids too, so that resumes still have them. The app does the same (SkillsScreen.kt).
 */
function skillsIn(typed: string, before: readonly Skill[]): Skill[] {
	const lines = typed.split("\n").map((l) => l.split("|").map((x) => x.trim())).filter(([name]) => name);
	const gone = [...before];
	const kept = lines.map(([name]) => {
		const at = gone.findIndex((s) => s.name.toLowerCase() === name.toLowerCase());
		return at < 0 ? undefined : gone.splice(at, 1)[0].id;
	});
	const renamed = kept.filter((id) => !id).length === gone.length ? gone.map((s) => s.id) : [];
	return lines.map(([name, icon = ""], i) => ({ id: kept[i] ?? renamed.shift() ?? newId(), name, icon }));
}

const groupOf = (b: Basics, id: string): SkillGroup => {
	const group = b.skillGroups.find((g) => g.id === id);
	if (!group) throw new HttpError(404, "No such group of skills");
	return group;
};

async function skillsPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id");
	const group = id ? groupOf(await getBasics(c.env), id) : undefined;
	const path = `/profile/skills/${id ?? "new"}`;
	return show(
		c,
		{ title: group?.name ?? "New group of skills", path, section: "profile", head: TO_PROFILE },
		<>
			<Form action={path} card>
				{!group && <input type="hidden" name="id" value={newId()} />}
				<Line name="name" label="What the group is called" value={group?.name} hint="Like “Languages” or “Databases”" maxlength={80} required />
				<Area name="skills" label="Skills" value={skillLines(group)} hint="One on a line. For its picture on your website, add its name at simpleicons.org after a line like this: Next.js | nextdotjs" rows={12} required />
				<FormEnd save="Save the skills" cancel="/profile" />
			</Form>
			{group && <Act action={`${path}/delete`} label="Delete this group" kind="danger" icon="trash" />}
		</>,
	);
}

export function profilePages(web: Web): void {
	web.get("/profile", profilePage);

	web.get("/profile/basics", basicsPage);
	web.get("/profile/photo", (c) => photoFile(c.env));
	onPost(
		web,
		"/profile/photo",
		async (c, form) => {
			const file = form.get("file");
			if (!(file instanceof File) || !file.name) throw new HttpError(400, "Choose a photo");
			if (file.size > PHOTO_MAX) throw new HttpError(413, "The photo is too large: at most 2 MB");
			await setPhoto(c.env, c.var.owner, await file.arrayBuffer());
			return { to: "/profile/basics#photo", says: "Photo saved" };
		},
		basicsPage,
	);
	onPost(web, "/profile/photo/delete", async (c) => {
		await removePhoto(c.env, c.var.owner);
		return { to: "/profile/basics#photo", says: "Photo taken away" };
	});
	onPost(
		web,
		"/profile/basics",
		async (c, form) => {
			const texts = Object.fromEntries(["name", "email", "phone", "location", "visa", "earliestStart"].map((name) => [name, textOf(form, name)]));
			await updateBasics(c.env, c.var.owner, { ...texts, links: linksOf(form) }, null);
			return { to: "/profile", says: "Basics saved" };
		},
		basicsPage,
	);

	const language = (form: FormData) => ({ language: textOf(form, "language"), level: textOf(form, "level") });
	onPost(
		web,
		"/profile/languages",
		async (c, form) => {
			await addLanguage(c.env, c.var.owner, { id: textOf(form, "id"), ...language(form) }, null);
			return { to: "/profile", says: "Language added" };
		},
		profilePage,
	);
	onPost(
		web,
		"/profile/languages/:id",
		async (c, form) => {
			await updateLanguage(c.env, c.var.owner, c.req.param("id")!, language(form), null);
			return { to: "/profile", says: "Language saved" };
		},
		profilePage,
	);
	onPost(web, "/profile/languages/:id/delete", async (c) => {
		await deleteLanguage(c.env, c.var.owner, c.req.param("id")!, null);
		return { to: "/profile", says: "Language deleted" };
	});

	/** The introductions are saved as one list. */
	const saveIntros = async (c: Ctx, change: (intros: Intro[]) => Intro[]) => updateBasics(c.env, c.var.owner, { intros: change((await getBasics(c.env)).intros) }, null);
	const intro = (id: string, form: FormData): Intro => ({ id, label: textOf(form, "label"), text: textOf(form, "text") });
	const saveSkills = async (c: Ctx, change: (groups: SkillGroup[]) => SkillGroup[]) => updateBasics(c.env, c.var.owner, { skillGroups: change((await getBasics(c.env)).skillGroups) }, null);
	web.get("/profile/skills/new", skillsPage);
	onPost(
		web,
		"/profile/skills/new",
		async (c, form) => {
			const added = { id: textOf(form, "id"), name: textOf(form, "name"), items: skillsIn(textOf(form, "skills"), []) };
			await saveSkills(c, (all) => [...all.filter((g) => g.id !== added.id), added]);
			return { to: "/profile", says: "Skills added" };
		},
		skillsPage,
	);
	web.get("/profile/skills/:id", skillsPage);
	onPost(
		web,
		"/profile/skills/:id",
		async (c, form) => {
			const before = groupOf(await getBasics(c.env), c.req.param("id")!);
			await saveSkills(c, (all) => all.map((g) => (g.id === before.id ? { id: g.id, name: textOf(form, "name"), items: skillsIn(textOf(form, "skills"), g.items) } : g)));
			return { to: "/profile", says: "Skills saved" };
		},
		skillsPage,
	);
	onPost(web, "/profile/skills/:id/delete", async (c) => {
		await saveSkills(c, (all) => all.filter((g) => g.id !== c.req.param("id")));
		return { to: "/profile", says: "Skills deleted" };
	});

	web.get("/profile/intros/new", introPage);
	onPost(
		web,
		"/profile/intros/new",
		async (c, form) => {
			const added = intro(textOf(form, "id"), form);
			await saveIntros(c, (all) => [...all.filter((i) => i.id !== added.id), added]);
			return { to: "/profile", says: "Introduction added" };
		},
		introPage,
	);
	web.get("/profile/intros/:id", introPage);
	onPost(
		web,
		"/profile/intros/:id",
		async (c, form) => {
			const id = c.req.param("id")!;
			introOf(await getBasics(c.env), id);
			await saveIntros(c, (all) => all.map((i) => (i.id === id ? intro(id, form) : i)));
			return { to: "/profile", says: "Introduction saved" };
		},
		introPage,
	);
	onPost(web, "/profile/intros/:id/delete", async (c) => {
		await saveIntros(c, (all) => all.filter((i) => i.id !== c.req.param("id")));
		return { to: "/profile", says: "Introduction deleted" };
	});
}
