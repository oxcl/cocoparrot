// The resumes: what each takes from the profile, and in which order.
import {
	Act, Actions, Button, Card, Choice, Facts, FileLink, Form, FormEnd, IconTile, Line, Marked, Options, Pill, Pills, Prose, Row, Rows, Section, textOf, textsOf,
} from "@coco/web-ui/pages";
import { plainWords } from "../emphasis";
import { addResume, deleteResume, getResume, publicSource, resumeFile, updateResume, type Resume } from "../cv/resumes";
import { chosen, SECTION_OF, type ChosenEntry, type Section as Part } from "../cv/selection";
import { HttpError, newId } from "../lib";
import { entryTitle } from "../profile/entry-data";
import { onPost, show, type Ctx, type Web } from "./view";
import { ENTRY_TYPES, newestFirst, SECTION_NAMES } from "./words";

const pathOf = (id: string) => `/profile/resumes/${id}`;
const where = (r: Resume) => (r.general ? "The main page of your website" : r.path ? `${r.path} on your website` : null);

/** The list on the profile. */
export const resumeRows = (resumes: Resume[]) => (
	<Section
		title="Resumes"
		id="resumes"
		action={
			<Button href="/profile/resumes/new" icon="plus">
				Add
			</Button>
		}
	>
		<Rows>
			{resumes.map((r) => (
				<Row href={pathOf(r.id)} lead={<IconTile name="file" tone="accent" />} title={r.name}>
					{r.headline && <div>{r.headline}</div>}
					{where(r) && <div>{where(r)}</div>}
				</Row>
			))}
		</Rows>
	</Section>
);

/** The list with `item` one place further up. */
function raised<T>(list: readonly T[], item: T | undefined, above: T | undefined): T[] {
	if (item === undefined || above === undefined) throw new HttpError(409, "It moved in the meantime. Look at it again");
	const rest = list.filter((x) => x !== item);
	return rest.toSpliced(rest.indexOf(above), 0, item);
}

const Up = ({ action, what }: { action: string; what: string }) => <Act action={action} label="Move up" icon="up" fields={{ what }} />;

async function resumePage(c: Ctx): Promise<Response> {
	const [r, source] = await Promise.all([getResume(c.env, c.req.param("id")!), publicSource(c.env)]);
	const now = chosen(r, source);
	const path = pathOf(r.id);
	const left = ENTRY_TYPES.flatMap((t) => newestFirst(source.entries.filter((e) => e.type === t.id && e.onCv && !now.entries.some((x) => x.id === e.id))));
	const part = (name: Part) => {
		if (name === "intro") return <Card class="pad"><Prose><Marked>{now.intro}</Marked></Prose></Card>;
		if (name === "languages") return <Card class="pad">{source.basics.languages.map((l) => `${l.language} (${l.level})`).join(", ")}</Card>;
		if (name === "skills") return <Card class="pad"><Facts facts={now.skillGroups.map((g) => ({ label: g.name, value: g.items.map((s) => s.name).join(", ") }))} /></Card>;
		return (
			<Rows>
				{now.entries.filter((e) => SECTION_OF[e.type] === name).map((e, i) => (
					<Row title={<a href={`${path}/entries/${e.id}`}>{entryTitle(e.type, e.data)}</a>}>
						{e.bullets.length > 0 && (
							<ul>
								{e.bullets.map((b) => (
									<li><Marked>{b.text}</Marked></li>
								))}
							</ul>
						)}
						<Actions>
							<Button href={`${path}/entries/${e.id}`} icon="edit">
								Change
							</Button>
							{i > 0 && <Up action={`${path}/up`} what={e.id} />}
						</Actions>
					</Row>
				))}
			</Rows>
		);
	};
	return show(
		c,
		{
			title: r.name,
			path,
			section: "profile",
			head: {
				back: { href: "/profile", label: "Profile" },
				lead: <IconTile name="file" size="l" />,
				about: [r.headline, r.email && `Shows ${r.email}`, r.general ? "Sent where no other fits, and what agents start from when they make a CV for a job." : null, where(r)].filter(Boolean).map((l) => <div>{l}</div>),
				actions: (
					<>
						<Button href={`${path}/edit`} icon="edit">
							Change
						</Button>
						<Button href={`${path}/skills`} icon="edit">
							Choose skills
						</Button>
						{!r.general && <Act action={`${path}/delete`} label="Delete" kind="danger" icon="trash" />}
					</>
				),
			},
		},
		<>
			{now.entries.length > 0 && <FileLink href={`${path}/cv.pdf`} name="Open the PDF" about="One page, made from your profile as it is now. What has no room there is only on the website" tone="red" away end={<Button href={`${path}/cv.pdf?save`} icon="download">Download</Button>} />}
			{now.sections.map((name, i) => (
				<Section title={SECTION_NAMES[name]} id={name} action={i > 0 ? <Up action={`${path}/up`} what={name} /> : undefined}>
					{part(name)}
				</Section>
			))}
			{left.length > 0 && (
				<Section title="Not on it" id="left">
					<Rows>
						{left.map((e) => {
							const type = ENTRY_TYPES.find((t) => t.id === e.type)!;
							return (
								<Row href={`${path}/entries/${e.id}`} lead={<IconTile name={type.icon} tone={type.tone} />} title={entryTitle(e.type, e.data)}>
									<div>{type.one}</div>
								</Row>
							);
						})}
					</Rows>
				</Section>
			)}
			{!now.entries.length && !left.length && <p class="muted">There is nothing in your profile yet that can be on a CV.</p>}
		</>,
	);
}

/** Its name, title, introduction and page. */
async function formPage(c: Ctx): Promise<Response> {
	const id = c.req.param("id");
	const [r, { basics }] = await Promise.all([id ? getResume(c.env, id) : undefined, publicSource(c.env)]);
	const path = r ? `${pathOf(r.id)}/edit` : "/profile/resumes/new";
	const back = r ? { href: pathOf(r.id), label: r.name } : { href: "/profile", label: "Profile" };
	return show(
		c,
		{ title: r ? "Change the resume" : "New resume", path, section: "profile", head: { back } },
		<Form action={path} card>
			{!r && <input type="hidden" name="id" value={newId()} />}
			<Line name="name" label="What you call it" value={r?.name} hint="Only you and the agents see this name." maxlength={100} required />
			<Line name="headline" label="Title" value={r?.headline} hint="Under your name, like “Backend Developer”" maxlength={120} />
			<Choice name="introId" label="Introduction" value={r?.introId ?? ""} options={[["", "None"], ...basics.intros.map((i) => [i.id, i.label || plainWords(i.text).slice(0, 60)] as const)]} />
			{!r?.general && <Line name="path" label="Page on your website" value={r?.path} placeholder="/backend" hint="Leave it empty when it isn't on your website." maxlength={100} />}
			<Options name="languages" label="Languages" hideLabel value={!r || r.sections.includes("languages") ? ["yes"] : []} options={[{ id: "yes", label: "Show my languages" }]} many />
			<FormEnd save={r ? "Save" : "Add the resume"} cancel={back.href} />
		</Form>,
	);
}

/** One entry on it: whether, with which lines. */
async function entryPage(c: Ctx): Promise<Response> {
	const [r, source] = await Promise.all([getResume(c.env, c.req.param("id")!), publicSource(c.env)]);
	const e = source.entries.find((x) => x.id === c.req.param("entry") && x.onCv);
	if (!e) throw new HttpError(404, "There is no such entry that can be on a CV");
	const on = r.entries.find((x) => x.id === e.id);
	const lines = source.bullets.filter((b) => b.entryId === e.id && b.author === "owner");
	const picked = on?.bullets.flatMap((id) => lines.find((b) => b.id === id) ?? []) ?? [];
	const coursework = (e.data.coursework ?? []) as string[];
	const path = `${pathOf(r.id)}/entries/${e.id}`;
	return show(
		c,
		{ title: entryTitle(e.type, e.data), path, section: "profile", head: { back: { href: pathOf(r.id), label: r.name } } },
		<>
			<Form action={path} card>
				<Options name="on" label="On this resume" hideLabel value={on || !c.get("typed") ? ["yes"] : []} options={[{ id: "yes", label: "On this resume" }]} many />
				<Line name="title" label="Another title on this resume" value={on?.title} hint="Leave it empty to keep the one of the entry." maxlength={200} />
				{lines.length ? (
					<Options name="bullets" label="Lines" value={picked.map((b) => b.id)} options={lines.map((b) => ({ id: b.id, label: plainWords(b.text) }))} many ticks />
				) : (
					<p class="muted">
						You haven't written lines for it yet. <a href={`/profile/entries/${e.id}#bullets`}>Write one</a>
					</p>
				)}
				{coursework.length > 0 && <Options name="coursework" label="Coursework" value={on?.coursework ?? coursework} options={coursework.map((x) => ({ id: x, label: x }))} many ticks flow />}
				<FormEnd save="Save" cancel={pathOf(r.id)} />
			</Form>
			{picked.length > 1 && (
				<Section title="Order of the lines">
					<Rows>
						{picked.map((b, i) => (
							<Row title={<Marked>{b.text}</Marked>}>{i > 0 && <Actions><Up action={`${path}/up`} what={b.id} /></Actions>}</Row>
						))}
					</Rows>
				</Section>
			)}
		</>,
	);
}

async function skillsPage(c: Ctx): Promise<Response> {
	const [r, { basics }] = await Promise.all([getResume(c.env, c.req.param("id")!), publicSource(c.env)]);
	const path = `${pathOf(r.id)}/skills`;
	const shown = r.skillGroups.filter((g) => basics.skillGroups.some((x) => x.id === g.id));
	const nameOf = (id: string) => shown.find((g) => g.id === id)?.name || basics.skillGroups.find((g) => g.id === id)!.name;
	return show(
		c,
		{ title: "Skills on it", path, section: "profile", head: { back: { href: pathOf(r.id), label: r.name } } },
		<>
			{!basics.skillGroups.length && (
				<p class="muted">
					Your profile has no skills yet. <a href="/profile/skills/new">Add some</a>
				</p>
			)}
			{basics.skillGroups.length > 0 && (
				<Form action={path} card>
					{basics.skillGroups.map((g) => {
						const on = shown.find((x) => x.id === g.id);
						return (
							<>
								<Options name="items" label={g.name} value={on?.items ?? []} options={g.items.map((s) => ({ id: s.id, label: s.name }))} many ticks flow />
								{on && <Line name={`name-${g.id}`} label={`Another name for “${g.name}” on this resume`} value={on.name} maxlength={80} />}
							</>
						);
					})}
					<FormEnd save="Save the skills" cancel={pathOf(r.id)} />
				</Form>
			)}
			{shown.length > 1 && (
				<Section title="Order of the groups">
					<Rows>
						{shown.map((g, i) => (
							<Row title={nameOf(g.id)}>{i > 0 ? <Actions><Up action={`${path}/up`} what={g.id} /></Actions> : <Pills><Pill>First</Pill></Pills>}</Row>
						))}
					</Rows>
				</Section>
			)}
		</>,
	);
}

export function resumePages(web: Web): void {
	const idOf = (c: Ctx) => c.req.param("id")!;
	const save = (c: Ctx, body: Record<string, unknown>) => updateResume(c.env, c.var.owner, idOf(c), body, null);
	const basic = (form: FormData) => ({ name: textOf(form, "name"), headline: textOf(form, "headline"), introId: textOf(form, "introId") || null, ...(form.has("path") && { path: textOf(form, "path").trim() }) });
	/** The order with languages in it, or not. */
	const withLanguages = (sections: readonly Part[], form: FormData): Part[] => [...sections.filter((s) => s !== "languages" || form.has("languages")), ...(form.has("languages") && !sections.includes("languages") ? ["languages" as const] : [])];

	web.get("/profile/resumes/new", formPage);
	onPost(
		web,
		"/profile/resumes/new",
		async (c, form) => {
			const { value } = await addResume(c.env, c.var.owner, { id: textOf(form, "id"), ...basic(form) }, null);
			if (!form.has("languages")) await updateResume(c.env, c.var.owner, value.id, { sections: withLanguages(value.sections, form) }, null);
			return { to: pathOf(value.id), says: "Resume added. Choose what is on it" };
		},
		formPage,
	);
	web.get("/profile/resumes/:id", resumePage);
	web.get("/profile/resumes/:id/cv.pdf", (c) => resumeFile(c.env, idOf(c), c.req.query("save") !== undefined));
	web.get("/profile/resumes/:id/edit", formPage);
	onPost(
		web,
		"/profile/resumes/:id/edit",
		async (c, form) => {
			await save(c, { ...basic(form), sections: withLanguages((await getResume(c.env, idOf(c))).sections, form) });
			return { to: pathOf(idOf(c)), says: "Resume saved" };
		},
		formPage,
	);
	onPost(web, "/profile/resumes/:id/delete", async (c) => {
		await deleteResume(c.env, c.var.owner, idOf(c), null);
		return { to: "/profile", says: "Resume deleted" };
	});

	/** A section, or an entry within its section. */
	onPost(web, "/profile/resumes/:id/up", async (c, form) => {
		const [r, source] = await Promise.all([getResume(c.env, idOf(c)), publicSource(c.env)]);
		const now = chosen(r, source);
		const what = textOf(form, "what");
		const entry = now.entries.find((e) => e.id === what);
		if (entry) {
			const beside = now.entries.filter((e) => e.type === entry.type).map((e) => e.id);
			await save(c, { entries: raised(r.entries, r.entries.find((e) => e.id === what), r.entries.find((e) => e.id === beside[beside.indexOf(what) - 1])) });
		} else {
			const at = now.sections.indexOf(what as Part);
			await save(c, { sections: raised([...new Set([...r.sections, ...now.sections])], now.sections[at], now.sections[at - 1]) });
		}
		return { to: pathOf(idOf(c)), says: "Moved up" };
	});

	web.get("/profile/resumes/:id/entries/:entry", entryPage);
	onPost(
		web,
		"/profile/resumes/:id/entries/:entry",
		async (c, form) => {
			const [r, source] = await Promise.all([getResume(c.env, idOf(c)), publicSource(c.env)]);
			const id = c.req.param("entry")!;
			const old = r.entries.find((e) => e.id === id);
			if (!form.has("on")) {
				await save(c, { entries: r.entries.filter((e) => e !== old) });
				return { to: pathOf(r.id), says: old ? "Not on it any more" : "Not on it" };
			}
			const ticked = textsOf(form, "bullets");
			// Those that were on it keep their order, new ones come after them.
			const bullets = [...(old?.bullets.filter((b) => ticked.includes(b)) ?? []), ...ticked.filter((b) => !old?.bullets.includes(b))];
			const all = (source.entries.find((e) => e.id === id)?.data.coursework ?? []) as string[];
			const coursework = textsOf(form, "coursework");
			const entry: ChosenEntry = { id, title: textOf(form, "title"), bullets, ...(coursework.length < all.length && { coursework }) };
			await save(c, { entries: old ? r.entries.map((e) => (e === old ? entry : e)) : [...r.entries, entry] });
			return { to: pathOf(r.id), says: "Saved" };
		},
		entryPage,
	);
	onPost(web, "/profile/resumes/:id/entries/:entry/up", async (c, form) => {
		const [r, source] = await Promise.all([getResume(c.env, idOf(c)), publicSource(c.env)]);
		const entry = chosen(r, source).entries.find((e) => e.id === c.req.param("entry"));
		const ids = entry?.bullets.map((b) => b.id) ?? [];
		const at = ids.indexOf(textOf(form, "what"));
		await save(c, { entries: r.entries.map((e) => (e.id === entry?.id ? { ...e, bullets: raised(ids, ids[at], ids[at - 1]) } : e)) });
		return { to: `${pathOf(r.id)}/entries/${c.req.param("entry")}`, says: "Moved up" };
	});

	web.get("/profile/resumes/:id/skills", skillsPage);
	onPost(
		web,
		"/profile/resumes/:id/skills",
		async (c, form) => {
			const [r, { basics }] = await Promise.all([getResume(c.env, idOf(c)), publicSource(c.env)]);
			const ticked = textsOf(form, "items");
			const picked = basics.skillGroups.map((g) => ({ id: g.id, name: textOf(form, `name-${g.id}`), items: g.items.map((s) => s.id).filter((s) => ticked.includes(s)) })).filter((g) => g.items.length);
			const place = (id: string) => (r.skillGroups.findIndex((g) => g.id === id) + 1 || 1000);
			await save(c, { skillGroups: picked.sort((a, b) => place(a.id) - place(b.id)) });
			return { to: pathOf(r.id), says: "Skills saved" };
		},
		skillsPage,
	);
	onPost(web, "/profile/resumes/:id/skills/up", async (c, form) => {
		const [r, { basics }] = await Promise.all([getResume(c.env, idOf(c)), publicSource(c.env)]);
		const shown = r.skillGroups.filter((g) => basics.skillGroups.some((x) => x.id === g.id));
		const at = shown.findIndex((g) => g.id === textOf(form, "what"));
		await save(c, { skillGroups: raised(shown, shown[at], shown[at - 1]) });
		return { to: `${pathOf(r.id)}/skills`, says: "Moved up" };
	});
}
