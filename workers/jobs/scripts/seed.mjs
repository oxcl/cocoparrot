// Fills a local Coco Jobs with made-up data through its API: a profile, and jobs that an agent takes through the whole
// cycle (find, judge, research, write), with the owner rewriting, answering and submitting in between.
//
//   node scripts/seed.mjs --user tester --password "<passphrase>" [--jobs http://127.0.0.1:8789] [--auth http://127.0.0.1:8787]
//
// Local only: it refuses any other server. Run it once on an empty database (docs/APKSIM.md says how to start the workers).
import { randomUUID } from "node:crypto";
import { parseArgs } from "node:util";

const { values: args } = parseArgs({
	options: {
		jobs: { type: "string", default: "http://127.0.0.1:8789" },
		auth: { type: "string", default: "http://127.0.0.1:8787" },
		user: { type: "string", default: "tester" },
		password: { type: "string" },
	},
});
const stop = (why) => {
	console.error(why);
	process.exit(1);
};
for (const address of [args.jobs, args.auth]) {
	if (!URL.canParse(address) || !["localhost", "127.0.0.1", "[::1]"].includes(new URL(address).hostname)) stop(`${address} isn't on this computer. The seed only fills a local server.`);
}
if (!args.password) stop("Give the password of the local test user: --password …");

async function call(address, token, method, path, body) {
	const res = await fetch(new URL(path, address), {
		method,
		// A redirect could lead off this computer.
		redirect: "error",
		headers: { "Content-Type": "application/json", ...(token && { Authorization: `Bearer ${token}` }) },
		body: body && JSON.stringify(body),
	});
	const answer = await res.json();
	if (!res.ok) throw new Error(`${method} ${path}: ${res.status} ${JSON.stringify(answer)}`);
	return answer;
}

const { accessToken } = await call(args.auth, null, "POST", "/v1/login", { username: args.user, password: args.password, app: "jobs", client: { kind: "cli", name: "Seed" } });
if (!accessToken) stop("This user has two-step verification on. Use a test user without it.");
const owner = (method, path, body) => call(args.jobs, accessToken, method, `/api${path}`, body);
if ((await owner("GET", "/profile")).entries.length) stop("There is a profile here already. The seed is for an empty database.");

const dayAgo = (n) => new Date(Date.now() - n * 86_400_000).toISOString().slice(0, 10);

// ---------- The owner's profile and search ----------

const [intro, generalist, languages, databases, tools] = Array.from({ length: 5 }, () => randomUUID());
const skills = (id, name, list) => ({ id, name, items: list.map(([skill, icon]) => ({ id: randomUUID(), name: skill, icon })) });
const skillGroups = [
	skills(languages, "Languages", [["TypeScript", "typescript"], ["Kotlin", "kotlin"], ["SQL"], ["Go", "go"]]),
	skills(databases, "Databases", [["PostgreSQL", "postgresql"], ["PostGIS"], ["SQLite", "sqlite"]]),
	skills(tools, "Other", [["Git", "git"], ["Linux", "linux"], ["Docker", "docker"]]),
];
await owner("PUT", "/profile/basics", {
	name: "Robin Example",
	email: "robin@example.com",
	phone: "+49 30 1234567",
	location: "Berlin, Germany",
	links: [{ label: "GitHub", url: "https://github.com/example" }],
	visa: "Citizen of the EU, no visa needed",
	earliestStart: "One month after signing",
	intros: [{ id: intro, label: "Backend", text: "Backend engineer who likes small teams, plain code and maps. Four years of services that people use **every day**{hl}." }, { id: generalist, label: "General", text: "Engineer who builds a thing whole, from the database to the screen." }],
	skillGroups,
});
for (const [language, level] of [["German", "native"], ["English", "C1"], ["Persian", "B1"]]) await owner("POST", "/profile/languages", { language, level });

const entry = (type, data, onCv = true) => owner("POST", "/profile/entries", { type, onCv, data });
const material = (entryId, text) => owner("POST", "/profile/material", { entryId, text });
const bullet = (entryId, text, sources, skills = []) => owner("POST", "/profile/bullets", { entryId, text, sources, skills });

const work = await entry("job", { organization: "Beispiel Logistik GmbH", title: "Backend engineer", about: "Plans tours for delivery vans", start: "2022-04", weeklyHours: 40, location: "Berlin", reference: "Alex Muster, team lead, alex@example.com" });
const route = await material(work.id, "Rewrote the route planner. The old one took 40 seconds for a day's tour of one van, the new one takes under two. Postgres with PostGIS, TypeScript on Node.\n\nThe drivers got their tours half an hour earlier in the morning, which was the whole point.");
const onCall = await material(work.id, "I was on call every fourth week. In the first year there were about three alarms a week, in the last about one a month, because I fixed what caused them instead of restarting it.");
const planner = await bullet(work.id, "Rewrote the route planner: a day's tour in under two seconds instead of forty", [route.id], ["TypeScript", "PostGIS"]);
const alarms = await bullet(work.id, "Brought alarms down from three a week to one a month", [onCall.id], ["Operations"]);
const app = await entry("project", { title: "Radkarte, an offline map for cyclists", status: "shipped", summary: "An app that shows **every cycle path of a region**{hl} and works **without a connection**{ul}.", note: "~120 stars", tags: ["Kotlin", "SQLite", "MapLibre"], links: [{ label: "Website", url: "https://radkarte.example.com", kind: "live" }, { label: "GitHub", url: "https://github.com/example/radkarte", kind: "source" }], users: "About 2,000 people, mostly in Brandenburg" });
const tiles = await material(app.id, "The map works without a connection. Tiles are packed per region into one SQLite file, and the app fetches only what changed since the last time. I built all of it on my own in the evenings.");
const offline = await bullet(app.id, "Built an offline map for cyclists that about 2,000 people use", [tiles.id], ["Kotlin", "SQLite"]);
const study = await entry("education", { degree: "B.Sc.", field: "Computer science", school: "Beispiel-Hochschule Berlin", location: "Berlin", start: "2018-10", end: "2021", certificate: "received", notes: "Finished while working", coursework: ["Databases", "Computer networks", "Operating systems"] });
await entry("volunteer", { organization: "Fahrradwerkstatt e. V.", title: "Repairs and the website", start: "2020-05", end: "2023-08", location: "Berlin" }, false);
await entry("writing", { title: "Why our map tiles live in SQLite", link: "https://blog.example.com/tiles", date: "2025-11-04" });
await material(null, "I work best in the morning and like to have the afternoon without meetings.");

/** All skills of a group, or those with these names. */
const pick = (id, names, name) => ({ id, name, items: skillGroups.find((g) => g.id === id).items.filter((x) => !names || names.includes(x.name)).map((x) => x.id) });
const [general] = (await owner("GET", "/resumes")).resumes;
await owner("PUT", `/resumes/${general.id}`, {
	headline: "Software Engineer",
	introId: generalist,
	sections: ["intro", "experience", "projects", "education", "skills", "languages"],
	entries: [{ id: work.id, bullets: [planner.id, alarms.id] }, { id: app.id, bullets: [offline.id] }, { id: study.id }],
	skillGroups: [pick(languages), pick(databases), pick(tools)],
});
await owner("POST", "/resumes", {
	name: "Backend",
	path: "/backend",
	headline: "Backend Developer",
	introId: intro,
	sections: ["intro", "skills", "experience", "projects", "education"],
	entries: [{ id: work.id, title: "Backend developer", bullets: [alarms.id, planner.id] }, { id: study.id, coursework: ["Databases"] }],
	skillGroups: [pick(databases), pick(languages, ["TypeScript", "SQL"]), pick(tools, ["Linux", "Docker"], "Tools")],
});

const EUR = (amount, per = "year") => ({ amount, currency: "EUR", per });
await owner("POST", "/searches", { kinds: ["Backend developer", "Platform engineer"], countries: ["Germany", "Netherlands"], pay: EUR(65_000), languages: ["English", "German"], note: "A small company that makes something people use outside: maps, bikes, trains, weather. Berlin is better." });
await owner("POST", "/searches", { kinds: ["IT"], workplace: "remote", languages: ["English"] });
await owner("POST", "/searches", { workplace: "on_site", countries: ["Netherlands"], pay: EUR(4_523, "month"), sponsor: true, enabled: false });
await owner("PUT", "/search", { sources: ["The companies' own career pages", "Local job boards"], companies: ["Kartenwerk", "Gleisblick"], avoid: ["Gambling", "Agencies that lend out developers"] });
await owner("PUT", "/settings", { websiteUrl: "https://robin.example.com", mailDomain: "example.com", guideText: "Write to me in simple English. If a posting is in German, keep names and titles in German." });

// ---------- The agent ----------

const { agent, key } = await owner("POST", "/agents", { name: "Scout", rights: ["search", "work"] });
const scout = (method, path, body) => call(args.jobs, key, method, `/api${path}`, body);
const { run } = await scout("POST", "/runs", { key: "first run", purpose: "Look for new backend jobs and prepare what was approved" });

/** Asks for what is next, which has to be this one piece: below, every job is finished before the next one waits for something. */
async function nextWork(kind, job) {
	const next = await scout("POST", "/work/next");
	if (next.kind !== kind || next.work.length !== 1) throw new Error(`Expected ${kind} work for ${job.title}, got ${next.work.length} of ${next.kind}`);
	return next.work[0];
}
async function doWork(kind, job, result) {
	const { id, claim } = await nextWork(kind, job);
	return scout("POST", `/work/${id}/complete`, { claim, runId: run.id, ...result });
}

const posting = (company, title, asks) =>
	`${title} at ${company}\n\nWe are twelve people and build software that is used outdoors. You will own a service from the first line to the pager.\n\nWhat we ask for\n- ${asks.join("\n- ")}\n\nWhat we offer\n- 30 days of holiday\n- An office by the canal, or your own desk\n\nThe form asks for your name, when you can start, and why you want to work with us.`;

async function found(company, title, over = {}) {
	const slug = `${company}-${title}`.toLowerCase().replace(/[^a-z]+/g, "-");
	const job = { url: `https://jobs.example.com/${slug}`, company, title, location: "Berlin, or remote in Germany", source: "Local job board", posting: posting(company, title, ["TypeScript or Kotlin", "SQL", "You have run what you wrote"]), postedOn: dayAgo(2), salary: "68,000 to 78,000 euros a year", language: "English", visa: "unknown", runId: run.id, ...over };
	return (await scout("POST", "/jobs", job)).job;
}
const judge = (job, verdict, priority, line, reasons) => doWork("judge", job, { verdict, ...(priority && { priority }), line, reasons });
const research = (job) =>
	doWork("research", job, {
		product: `${job.company} makes maps and timetables for people on their way, sold to cities and transport companies.`,
		stack: "TypeScript, Kotlin, Postgres with PostGIS (from the postings and the public code)",
		news: `${dayAgo(60)}: a second city signed up. ${dayAgo(200)}: the app was rewritten.`,
		funding: "unknown",
		blog: "https://blog.example.com: writes about tiles and offline data",
		github: "https://github.com/example: the map renderer is public",
		contacts: [
			{ name: "Mika Muster", role: "Engineering lead", link: "https://example.com/team/mika", facts: "Gave a talk about offline maps last spring.", matching: "Radkarte solves the same problem: tiles without a connection." },
			{ name: "Sascha Beispiel", role: "Recruiter", link: "https://example.com/team/sascha", facts: "Named in the posting as the one to ask.", matching: "Asks for people who ran what they built; the on-call years fit." },
		],
	});
const WHY = "Why do you want to work with us?";
const TEAM = "How many people worked on the largest project you were part of?";
/** An application with one draft to rewrite, one answer to check and one question. */
const write = (job, over = {}) =>
	doWork("write", job, {
		cv: { introId: intro, entries: [{ id: work.id, bullets: [planner.id, "alarms"] }, { id: app.id, bullets: [offline.id] }] },
		drafts: [{ key: "alarms", entryId: work.id, text: "Reduced alert volume by over 90% through systematic root-cause remediation across the on-call rotation", sources: [onCall.id], skills: ["Operations"], angle: "Reliability" }],
		letter: { text: `Dear ${job.company} team,\n\nYou make maps for people who are outside. In my own time I built Radkarte, a map that works without a connection.\n\nI would like to do that work with you.\n\nKind regards,`, sources: [tiles.id] },
		answers: [
			{ question: "Your full name", basics: "name" },
			{ question: "When can you start?", basics: "earliestStart" },
			{ question: WHY, text: `${job.company} makes maps for people who are outside, which is what I built in my own time.`, sources: [tiles.id] },
		],
		questions: [{ question: TEAM, why: "The posting asks for work in a team of your size, and the material doesn't say", entryId: work.id }],
		...over,
	});
/** An application that needs nothing from the owner. */
const writeAll = (job) => write(job, { cv: { introId: intro, entries: [{ id: work.id, bullets: [planner.id] }, { id: app.id, bullets: [offline.id] }] }, drafts: [], questions: [], answers: [{ question: "Your full name", basics: "name" }, { question: "When can you start?", basics: "earliestStart" }] });

/** Does the open items of a job as the owner. */
async function ownWords(job) {
	const { items } = await owner("GET", `/jobs/${job.id}`);
	for (const item of items) {
		const act = (name, body) => owner("POST", `/today/${item.id}/${name}`, body);
		if (item.type === "answer") await act("answer", { text: "Five of us worked on the route planner: three developers, a designer and the dispatcher who knew all the tours." });
		else if (item.type === "rewrite" && item.data.kind === "bullet") await act("rewrite", { text: "Fixed what woke us up at night: from three alarms a week to one a month" });
		else if (item.type === "rewrite") await act("rewrite", { text: "I built an offline map for cyclists in my evenings. I would like to do that all day, with people who care about it too." });
	}
}
/** The owner sends it, and the agent drafts what to write to the people there. */
async function submit(job) {
	await owner("POST", `/jobs/${job.id}/submitted`, {});
	const { items } = await owner("GET", `/jobs/${job.id}`);
	const to = items.filter((i) => i.type === "message");
	if (to.length) await doWork("message", job, { messages: to.map((i) => ({ id: i.id, text: "Hi, I saw your talk about maps without a connection. My map for cyclists gave up on every update in the forest. How do you send only what changed?", sources: [], reach: "https://people.example.com/profile" })) });
}
const approve = (line) => [line, ["The posting asks for TypeScript and SQL; the last job used both", "It is a small team that runs what it builds", "The salary is above the minimum"]];

// ---------- Jobs in every state ----------

// The whole way: judged, researched, written, rewritten, asked again, sent.
const sent = await found("Kartenwerk", "Backend engineer, map data");
await judge(sent, "apply", 5, ...approve("Map data, a small team and the stack of your last job"));
await research(sent);
await write(sent);
await ownWords(sent);
await write(sent, { drafts: [], questions: [], cv: { introId: intro, entries: [{ id: work.id, bullets: [planner.id] }, { id: app.id, bullets: [offline.id] }] } });
await ownWords(sent);
await submit(sent);

const open = await found("Gleisblick", "Software engineer for live timetables", { postedOn: dayAgo(1), deadline: dayAgo(-12) });
await judge(open, "apply", 5, ...approve("Live data about trains, asked for by name in your search"));
await research(open);
await write(open);

const ready = await found("Wetterhaus Nord", "Backend engineer (Kotlin)", { location: "Hamburg", postedOn: dayAgo(3), deadline: dayAgo(-20) });
await judge(ready, "apply", 4, ...approve("Weather for sailors, Kotlin on the server"));
await research(ready);
await writeAll(ready);

const interview = await found("Stadtrad Leipzig", "Engineer for the rental platform", { location: "Leipzig", postedOn: dayAgo(9) });
await judge(interview, "apply", 4, ...approve("Bikes, and a service you would own alone"));
await research(interview);
await writeAll(interview);
await submit(interview);
await owner("POST", "/jobs/status", { ids: [interview.id], status: "interview" });

const rejected = await found("Fahrplan & Söhne", "Platform engineer", { postedOn: dayAgo(30) });
await judge(rejected, "apply", 4, ...approve("Timetables again, with a larger team"));
await research(rejected);
await writeAll(rejected);
await submit(rejected);
const { key: clerk } = await owner("POST", "/agents", { name: "Clerk", rights: ["manage"] });
await call(args.jobs, clerk, "POST", "/api/jobs/status", { ids: [rejected.id], status: "rejected", reason: "They chose someone with more years in Kubernetes" });

const no = await found("Glückspilz Gaming", "Backend engineer", { location: "Malta", salary: "90,000 euros a year", postedOn: dayAgo(5) });
await judge(no, "skip", null, "Online gambling, which you want to avoid", ["The company runs betting sites"]);

const stuck = await found("Funkloch Mobil", "Network engineer", { postedOn: dayAgo(6) });
await judge(stuck, "apply", 3, ...approve("Maps of where there is no reception"));
for (let i = 0; i < 3; i++) {
	const { id, claim } = await nextWork("research", stuck);
	await scout("POST", `/work/${id}/release`, { claim, problem: "The company's website doesn't answer" });
}

// What is left waiting: research, judging, and an application the owner said something about.
const doubtful = await found("Gesellschaft für angewandte Geoinformatik und Verkehrsforschung", "Senior backend engineer for the planning and simulation of public transport networks", { location: "Amsterdam, two days a week in the office", salary: "unknown", postedOn: dayAgo(4) });
await judge(doubtful, "apply", 1, "It fits the work, but the office is in Amsterdam two days a week and the salary isn't said: is that worth a call?", ["The work is what the search asks for", "Two days a week in Amsterdam", "The posting doesn't say what it pays"]);
await found("Pegelstand", "Software engineer", { location: "Remote in Germany", postedOn: dayAgo(0) });
await owner("POST", "/jobs", { url: "https://careers.example.org/openings/4711" });
await owner("POST", `/jobs/${open.id}/notes`, { text: "I know their app. The delay display is good, the map isn't. Worth a sentence." });

await scout("POST", "/profile/material", { entryId: app.id, text: "The repository has 412 commits over two years. Region files are built by a nightly job and signed.", source: { repository: "example/radkarte", commit: "4f2a9c1", link: "https://github.com/example/radkarte" }, runId: run.id });
await scout("POST", `/runs/${run.id}/close`, {
	looked: 34,
	found: 9,
	skipped: [
		{ title: "Java developer", company: "Leihkraft GmbH", url: "https://jobs.example.com/java", reason: "An agency that lends out developers, which is to be avoided" },
		{ title: "Working student, data", company: "Kartenwerk", reason: "Not a full position" },
	],
	problems: "One job board wanted a sign-in and wasn't read.",
});

console.log(`Done. ${agent.name} and Clerk are the agents; sign in at ${args.jobs} as ${args.user}.`);
