// A small Coco Calendar for the tests of invitations, in plain JavaScript because Miniflare loads auxiliary workers as they
// are. What it does depends on the event's UID:
//   down…       every call throws                hang…       eventStatus never answers
//   noaccess…   the user has no calendar app     ext…        it is in a Google or Outlook calendar
//   extfail…    that calendar's provider fails   extlogin…   its account has to be connected again
//   importfail… it can't be stored
import { WorkerEntrypoint } from "cloudflare:workers";

let calls = [];
/** "<user> <uid>" → { sequence, response } */
const own = new Map();
const external = new Map();

const field = (ics, name) => new RegExp(`^${name}:(.*)$`, "m").exec(ics)?.[1].trim();

export class CalendarService extends WorkerEntrypoint {
	/** For the tests: what was called since the last time. */
	takeCalls() {
		const taken = calls;
		calls = [];
		return taken;
	}

	async eventStatus(userId, events) {
		calls.push(["eventStatus", userId, events]);
		if (events.some((e) => e.uid.startsWith("down"))) throw new Error("calendar is down");
		if (events.some((e) => e.uid.startsWith("hang"))) await new Promise((r) => setTimeout(r, 20_000));
		if (events.some((e) => e.uid.startsWith("noaccess"))) return [];
		return events.map(({ uid, sequence }) => {
			const key = `${userId} ${uid}`;
			const mine = own.get(key);
			if (uid.startsWith("ext")) return { uid, eventId: `x-${uid}`, calendar: { id: "g1", name: "Work", external: true }, response: external.get(key) ?? null, outdated: false };
			return { uid, eventId: mine ? `e-${uid}` : null, calendar: mine ? { id: "c1", name: "Calendar", external: false } : null, response: mine?.response ?? null, outdated: !!mine && sequence > mine.sequence };
		});
	}

	async importIcs(userId, ics, options) {
		calls.push(["importIcs", userId, ics, options]);
		const uid = field(ics, "UID");
		if (uid.startsWith("down")) throw new Error("calendar is down");
		if (uid.startsWith("noaccess")) return { error: "app_not_allowed", status: 403 };
		if (uid.startsWith("importfail")) return { error: "too many events", status: 400 };
		if (field(ics, "METHOD") === "CANCEL" || options.response === "declined") own.delete(`${userId} ${uid}`);
		else own.set(`${userId} ${uid}`, { sequence: Number(field(ics, "SEQUENCE") ?? 0), response: options.response ?? null });
		return { events: await this.eventStatus(userId, [{ uid, sequence: 0, occurrence: null }]) };
	}

	async respondExternal(userId, accountId, uid, occurrence, response) {
		calls.push(["respondExternal", userId, accountId, uid, occurrence, response]);
		if (uid.startsWith("down")) throw new Error("calendar is down");
		if (uid.startsWith("noaccess")) return { error: "app_not_allowed", status: 403 };
		if (uid.startsWith("extfail")) return { error: "could not reach the provider", status: 502 };
		if (uid.startsWith("extlogin")) return { error: "the account has to be connected again in Coco Mail", status: 401 };
		if (!uid.startsWith("ext")) return { handled: false };
		external.set(`${userId} ${uid}`, response);
		return { handled: true };
	}
}

export default { fetch: () => new Response("not used") };
