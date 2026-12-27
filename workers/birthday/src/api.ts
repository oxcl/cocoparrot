import { voiceRoutes } from "@coco/ai-sdk";
import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { HttpError, jsonErrorHandler, readJsonObject } from "@coco/worker-kit";
import { Hono } from "hono";
import { daysUntil, fromDayNumber, nextOccurrence, toIso, type CalDate } from "@coco/calendar";
import { localDate } from "./dates";
import { APP, now, type AppEnv } from "./lib";
import { createPerson, deletePeople, getPerson, listPeople, parsePerson, replacePerson, yearsAt, type Person } from "./people";
import { getSettings, updateSettings } from "./settings";
import { sync } from "./sync";

type Env = { Bindings: AppEnv; Variables: { identity: Identity } };

/** The public API (docs/birthday/API.md): the web app, the phones, CLIs and agents all use it. */
export const api = new Hono<Env>();

// Coco Auth: a Bearer access token (phones, CLIs), an API key (agents) or the web's cookies. Sessions must have been
// opened for birthday.
api.use("*", cocoAuth({ app: APP }));
api.route("/transcribe", voiceRoutes());
api.onError(jsonErrorHandler());

const userId = (c: { var: { identity: Identity } }) => c.var.identity.userId;

/** A person with, for each date, when it next comes round for someone whose today is `today`; the soonest date first. */
export function withNext(p: Person, today: CalDate) {
	return {
		...p,
		events: p.events
			.map((e) => {
				const occ = nextOccurrence(e.calendar, e.month, e.day, today);
				return {
					...e,
					/** The Gregorian date it next falls on, and the same date in the event's own calendar. */
					next: toIso(fromDayNumber("gregorian", occ.dayNumber)),
					nextDate: toIso(occ.date),
					daysAway: daysUntil(today, occ.dayNumber),
					turning: yearsAt(p, e, occ.date.y),
				};
			})
			.sort((a, b) => a.daysAway - b.daysAway),
	};
}

export const todayFor = async (env: AppEnv, uid: number) => localDate(now(), (await getSettings(env, uid)).timeZone);

api.get("/me", async (c) => {
	const i = c.var.identity;
	return c.json({ user: { id: i.userId, username: i.username, kind: i.kind }, settings: await getSettings(c.env, i.userId) });
});

api.get("/settings", async (c) => c.json(await getSettings(c.env, userId(c))));
api.put("/settings", async (c) => c.json(await updateSettings(c.env, userId(c), await readJsonObject(c))));

/** What a phone changed goes in, everything there is comes out. docs/birthday/API.md "Sync". */
api.post("/sync", async (c) => c.json(await sync(c.env, userId(c), await readJsonObject(c))));

// ---------- People ----------

api.get("/people", async (c) => {
	const today = await todayFor(c.env, userId(c));
	return c.json({ today: toIso(today), people: (await listPeople(c.env, userId(c))).map((p) => withNext(p, today)) });
});

api.post("/people", async (c) => {
	const p = await createPerson(c.env, userId(c), parsePerson(await readJsonObject(c)));
	return c.json(withNext(p, await todayFor(c.env, userId(c))), 201);
});

api.get("/people/:id", async (c) => c.json(withNext(await getPerson(c.env, userId(c), c.req.param("id")), await todayFor(c.env, userId(c)))));

/** Replaces the person and all their dates. */
api.put("/people/:id", async (c) => {
	const p = await replacePerson(c.env, userId(c), c.req.param("id"), parsePerson(await readJsonObject(c)));
	return c.json(withNext(p, await todayFor(c.env, userId(c))));
});

api.delete("/people/:id", async (c) => {
	if (!(await deletePeople(c.env, userId(c), [c.req.param("id")]))) throw new HttpError(404, "No such person");
	return c.json({ ok: true });
});
