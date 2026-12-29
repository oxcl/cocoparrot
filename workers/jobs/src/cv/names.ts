// The name of an application, or of a resume that isn't the general one: jh-desk. With it go together the address its CV
// shows (jh-desk@example.com), its page on the owner's website (/jh-desk) and the CV itself, so that an answer says which
// application it is for. docs/jobs/API.md "Names".
import type { AppEnv } from "../lib";

export const PREFIX = "jh-";

/** Ordinary words that say nothing about a job, a company or how many there are. */
const WORDS = `
	me hello hi hey mail inbox work contact write letter letters post box desk office studio home direct reach talk chat
	connect line note notes page paper pen pencil ink folder file card cards book books shelf table lamp window door key
	corner room hall porch attic garden yard bench gate path road street lane bridge harbor port dock pier island coast
	bay beach shore river stream lake pond spring creek valley hill hills mountain summit peak ridge cliff canyon meadow
	field forest woods grove tree oak pine cedar maple birch willow elm ash olive fig lemon orange apple pear plum peach
	cherry berry mint basil sage thyme clover fern moss ivy lily tulip rose iris daisy poppy violet lotus jasmine
	sun moon star stars sky cloud clouds rain snow wind breeze storm thunder dawn morning noon evening dusk night
	north south east west summer autumn winter april june july august monday friday sunday
	red blue green amber coral indigo teal silver golden copper bronze marble granite slate stone pebble sand clay
	fox wolf bear deer otter badger rabbit falcon heron robin sparrow swallow finch crane owl raven swan dolphin whale
	turtle panda koala tiger lion lynx
	bread butter honey coffee tea cocoa sugar salt pepper ginger vanilla almond walnut hazel cinnamon
	piano guitar violin cello flute drum melody rhythm tempo chorus song tune echo
	compass map atlas globe anchor sail boat ship canoe kayak train station platform ticket journey travel route
	lantern candle mirror clock watch bell basket bottle kettle teapot cup mug spoon bowl plate
	puzzle chess domino marbles kite balloon rocket orbit comet planet galaxy nova cosmos
	quartz crystal prism pixel canvas sketch palette easel frame gallery museum library archive journal column chapter
	story novel poem verse stanza signal beacon tower castle village town city square market plaza avenue
	cabin cottage lodge terrace balcony roof chimney fireplace blanket pillow
	velvet linen cotton wool denim button thread needle ribbon
	quiet calm bright clear simple open early daily steady gentle lucky happy sunny cosy
`.trim().split(/\s+/);

type Owner = "job_id" | "resume_id";

const word = () => WORDS[crypto.getRandomValues(new Uint32Array(1))[0] % WORDS.length];
/** So many single words that turn out to be taken, before it is two. */
const ONE_WORD_TRIES = 8;

/** Its name, which it gets when it is asked for the first time and keeps. */
export async function nameFor(env: AppEnv, owner: Owner, id: string): Promise<string> {
	for (let tries = 0; ; tries++) {
		const has = await env.DB.prepare(`SELECT name FROM jobs_names WHERE ${owner} = ?`).bind(id).first<string>("name");
		if (has) return has;
		// Taken, or somebody was faster for the same owner: look again.
		await env.DB.prepare(`INSERT OR IGNORE INTO jobs_names (name, ${owner}) VALUES (?, ?)`).bind(PREFIX + (tries < ONE_WORD_TRIES ? word() : `${word()}-${word()}`), id).run();
	}
}

/** SQL: the address to show for what `owner` (a condition on `names`) says: its own, or the one in the basics. */
export const emailOf = (owner: string): string =>
	`COALESCE((SELECT jobs_names.name || '@' || jobs_settings.mail_domain FROM jobs_names, jobs_settings WHERE ${owner} AND jobs_settings.mail_domain <> ''), (SELECT email FROM jobs_basics WHERE id = 1))`;

/** Where a CV leads on the web: to its own page when the website is told the pages, else to the homepage. "" for nowhere. */
export async function website(env: AppEnv): Promise<(path: string) => string> {
	const row = (await env.DB.prepare("SELECT website_url AS url, EXISTS (SELECT 1 FROM jobs_website_hook) AS told FROM jobs_settings WHERE id = 1").first<{ url: string; told: number }>())!;
	return (path) => (row.url && row.told && path && path !== "/" ? row.url.replace(/\/+$/, "") + path : row.url);
}

/** What stands on a CV beside what was chosen for it. */
export interface Reach {
	email: string;
	website: string;
}
