// Control, Search: what the agents look for, one search at a time, and the lists that hold for all of them.
import {
	Act, Actions, Area, Beside, Button, Choice, Empty, Form, FormEnd, Group, lineOf, Line, Options, Pill, Pills, Row, Rows, Section, textOf, textsOf,
} from "@coco/web-ui/pages";
import { HttpError, newId } from "../lib";
import { getSearch, updateSearchLists } from "../search";
import { addSearch, CURRENCIES, deleteSearch, getSavedSearch, mustHaves, PAY_HINTS, payText, PERIODS, searchSentence, searchTitle, updateSearch, type SavedSearch } from "../searches";
import type { Fields } from "../target";
import { onPost, show, type Ctx, type Web } from "./view";
import { COUNTRY_IDEAS, KIND_IDEAS, LANGUAGE_IDEAS, preview, SEARCH_LISTS, WORKPLACES } from "./words";

const HOME = "/control/search";
const LISTS = `${HOME}/lists`;
const IN_CONTROL = { section: "control", part: "search" } as const;
const TO_SEARCH = { back: { href: HOME, label: "Search" } };

async function searchPage(c: Ctx): Promise<Response> {
	const { searches } = await getSearch(c.env);
	const add = (
		<Button href={`${HOME}/new`} kind="primary" icon="plus">
			Add a search
		</Button>
	);
	return show(
		c,
		{ title: "Search", path: HOME, ...IN_CONTROL, head: { about: "What the agents look for. They read it at the start of every run, so a change counts from the next one." } },
		<>
			<Section title="Your searches" action={searches.length ? add : undefined}>
				{searches.length ? (
					<Rows>
						{searches.map((s) => (
							<Row
								title={<a href={`${HOME}/${s.id}`}>{searchTitle(s)}</a>}
								end={<Act action={`${HOME}/${s.id}/${s.enabled ? "off" : "on"}`} label={s.enabled ? "Switch off" : "Switch on"} />}
							>
								{s.title && <div>{searchSentence(s)}</div>}
								{mustHaves(s).map((m) => (
									<div>{m}</div>
								))}
								{s.note && <div class="muted">{preview(s.note, 140)}</div>}
								{!s.enabled && (
									<Pills>
										<Pill>Off</Pill>
									</Pills>
								)}
							</Row>
						))}
					</Rows>
				) : (
					<Empty action={add}>No searches yet. Tell your agents what to look for, like “IT jobs in Germany” or “Remote jobs anywhere in the world”.</Empty>
				)}
			</Section>
			{searches.length > 0 && (
				<Rows>
					<Row href={LISTS} title="More options">
						<div>Companies to watch, where to look and what to avoid, for all your searches</div>
					</Row>
				</Rows>
			)}
		</>,
	);
}

async function listsPage(c: Ctx): Promise<Response> {
	const lists = await getSearch(c.env);
	return show(
		c,
		{ title: "For all searches", path: LISTS, ...IN_CONTROL, head: TO_SEARCH },
		<Form action={LISTS}>
			<Group title="For all searches" about="All of these are optional. One on a line.">
				{SEARCH_LISTS.map((f) => (
					<Area name={f.id} label={f.label} value={lists[f.id].join("\n")} hint={f.hint} rows={3} />
				))}
			</Group>
			<FormEnd save="Save" cancel={HOME} />
		</Form>,
	);
}

/** Something to tick from what is offered, and a line for the rest. */
function Pick({ name, label, ideas, value }: { name: string; label: string; ideas: string[]; value: string[] }) {
	return (
		<>
			<Options name={name} label={label} hideLabel value={value} options={ideas.map((id) => ({ id, label: id }))} many ticks flow />
			<Line name={`${name}More`} label="Others, with commas between them" value={value.filter((v) => !ideas.includes(v)).join(", ")} />
		</>
	);
}
const picked = (form: FormData, name: string) => [...textsOf(form, name), ...textOf(form, `${name}More`).split(",")];

const SearchFields = ({ s }: { s?: SavedSearch }) => (
	<>
		<Group title="Title" about="Optional. Without one, it is called by what it looks for.">
			<Line name="title" label="Title" value={s?.title} maxlength={100} />
		</Group>
		<Group title="What kind of work?" about="Choose nothing for any kind.">
			<Pick name="kinds" label="What kind of work?" ideas={KIND_IDEAS} value={s?.kinds ?? []} />
		</Group>
		<Group title="Where?" about="Choose no country for anywhere in the world.">
			<Options name="workplace" label="Remote or on site" hideLabel value={[s?.workplace ?? "any"]} options={WORKPLACES} flow />
			<Pick name="countries" label="Countries" ideas={COUNTRY_IDEAS} value={s?.countries ?? []} />
		</Group>
		<Group title="What must it have?" about="Leave empty what doesn't matter.">
			<Beside>
				<Line name="amount" label="Pay at least" value={s?.pay ? String(s.pay.amount) : ""} inputmode="decimal" />
				<Choice name="currency" label="Currency" value={s?.pay?.currency ?? "EUR"} options={CURRENCIES.map((x) => [x, x] as const)} />
				<Choice name="per" label="For" value={s?.pay?.per ?? "year"} options={PERIODS.map((x) => [x, `A ${x}`.replace("A h", "An h")] as const)} />
			</Beside>
			{PAY_HINTS.map((h) => (
				<p class="muted">
					{h.country}: {payText(h.pay)}. {h.about}.
				</p>
			))}
			<b>Languages you can work in</b>
			<Pick name="languages" label="Languages you can work in" ideas={LANGUAGE_IDEAS} value={s?.languages ?? []} />
			<Options name="sponsor" label="Visa" hideLabel value={s?.sponsor ? ["yes"] : []} options={[{ id: "yes", label: "The employer has to sponsor a visa" }]} many />
		</Group>
		<Group title="Anything else?" about="Only if there is something the questions don't cover.">
			<Area name="note" label="In your own words" value={s?.note} rows={3} />
		</Group>
	</>
);

function readSearch(form: FormData): Fields {
	const typed = lineOf(form, "amount").replace(/\s/g, "");
	// A comma or point before three digits is for thousands: 48,000 and 48.000, but not 48,50.
	const amount = Number(typed.replace(/[.,](?=\d{3}(\D|$))/g, "").replace(",", "."));
	if (typed && !(amount > 0)) throw new HttpError(400, "The pay isn't a number");
	return {
		title: lineOf(form, "title"),
		kinds: picked(form, "kinds"),
		workplace: textOf(form, "workplace"),
		countries: picked(form, "countries"),
		pay: typed ? { amount, currency: textOf(form, "currency"), per: textOf(form, "per") } : null,
		languages: picked(form, "languages"),
		sponsor: textsOf(form, "sponsor").length > 0,
		note: textOf(form, "note"),
	};
}

const newPage = (c: Ctx): Promise<Response> =>
	show(
		c,
		{ title: "New search", path: `${HOME}/new`, ...IN_CONTROL, head: TO_SEARCH },
		<Form action={`${HOME}/new`}>
			<input type="hidden" name="id" value={newId()} />
			<SearchFields />
			<FormEnd save="Add the search" cancel={HOME} />
		</Form>,
	);

async function editPage(c: Ctx): Promise<Response> {
	const s = await getSavedSearch(c.env, c.req.param("id")!);
	const path = `${HOME}/${s.id}`;
	return show(
		c,
		{ title: searchTitle(s), path, ...IN_CONTROL, head: TO_SEARCH },
		<>
			<Form action={path}>
				<SearchFields s={s} />
				<FormEnd save="Save" cancel={HOME} />
			</Form>
			<Actions>
				<Act action={`${path}/delete`} label="Delete this search" kind="danger" icon="trash" />
			</Actions>
		</>,
	);
}

export function searchPages(web: Web): void {
	web.get(HOME, searchPage);
	web.get(LISTS, listsPage);
	onPost(
		web,
		LISTS,
		async (c, form) => {
			await updateSearchLists(c.env, c.var.owner, Object.fromEntries(SEARCH_LISTS.map((f) => [f.id, textOf(form, f.id).split("\n")])), null);
			return { to: HOME, says: "Saved" };
		},
		listsPage,
	);
	web.get(`${HOME}/new`, newPage);
	onPost(
		web,
		`${HOME}/new`,
		async (c, form) => {
			await addSearch(c.env, c.var.owner, { id: textOf(form, "id"), ...readSearch(form) }, null);
			return { to: HOME, says: "Search added" };
		},
		newPage,
	);
	web.get(`${HOME}/:id`, editPage);
	onPost(
		web,
		`${HOME}/:id`,
		async (c, form) => {
			await updateSearch(c.env, c.var.owner, c.req.param("id")!, readSearch(form), null);
			return { to: HOME, says: "Search saved" };
		},
		editPage,
	);
	for (const [name, enabled] of [["on", true], ["off", false]] as const) {
		onPost(web, `${HOME}/:id/${name}`, async (c) => {
			await updateSearch(c.env, c.var.owner, c.req.param("id")!, { enabled }, null);
			return { to: HOME, says: `Search switched ${name}` };
		});
	}
	onPost(web, `${HOME}/:id/delete`, async (c) => {
		await deleteSearch(c.env, c.var.owner, c.req.param("id")!, null);
		return { to: HOME, says: "Search deleted" };
	});
}
