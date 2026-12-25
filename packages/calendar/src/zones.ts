// Wall-clock time in a time zone <-> the moment it is (epoch ms). Offsets come from Intl; asking it is slow, so a zone's
// offsets are kept in blocks of 8 days, each with at most one change. Twin: android/core/calendar Zones.kt (java.time).
import { fromDayNumber, parseIso, toDayNumber, toIso } from "./dates";

const MINUTE = 60_000;
const BLOCK = 8 * 86_400_000;

/** The offset before and after `at` (epoch ms); `at` is Infinity when the block has no change. */
interface Block {
	before: number;
	after: number;
	at: number;
}
interface Zone {
	format: Intl.DateTimeFormat;
	blocks: Map<number, Block>;
}

const zones = new Map<string, Zone | null>();
const MAX_ZONES = 700;
const MAX_BLOCKS = 5000;

function zoneOf(name: string): Zone | null {
	const known = zones.get(name);
	if (known !== undefined) return known;
	let zone: Zone | null = null;
	// "+03:30" is a zone to some engines but not an IANA name.
	if (/^[A-Za-z]/.test(name)) {
		try {
			const format = new Intl.DateTimeFormat("en-US", {
				timeZone: name,
				calendar: "gregory",
				numberingSystem: "latn",
				hourCycle: "h23",
				year: "numeric",
				month: "numeric",
				day: "numeric",
				hour: "numeric",
				minute: "numeric",
				second: "numeric",
			});
			zone = { format, blocks: new Map() };
		} catch {
			// Not a zone: remembered as null.
		}
	}
	if (zones.size >= MAX_ZONES) zones.clear();
	zones.set(name, zone);
	return zone;
}

/** An IANA time zone name this machine knows. */
export const isTimeZone = (name: string): boolean => name.length <= 64 && zoneOf(name) !== null;

/** The offset from UTC at a moment, asked from Intl. */
function askOffset(zone: Zone, at: number): number {
	const p: Record<string, number> = {};
	for (const { type, value } of zone.format.formatToParts(at)) p[type] = Number(value);
	const wall = toDayNumber("gregorian", { y: p.year, m: p.month, d: p.day }) * 86_400 + p.hour * 3600 + p.minute * 60 + p.second;
	return (wall - Math.floor(at / 1000)) * 1000;
}

function blockAt(zone: Zone, index: number): Block {
	const known = zone.blocks.get(index);
	if (known) return known;
	let lo = index * BLOCK;
	let hi = lo + BLOCK;
	const before = askOffset(zone, lo);
	const after = askOffset(zone, hi);
	let at = Infinity;
	if (before !== after) {
		while (hi - lo > 1000) {
			const mid = lo + Math.floor((hi - lo) / 2000) * 1000;
			if (askOffset(zone, mid) === before) lo = mid;
			else hi = mid;
		}
		at = hi;
	}
	const block = { before, after, at };
	if (zone.blocks.size >= MAX_BLOCKS) zone.blocks.clear();
	zone.blocks.set(index, block);
	return block;
}

/** Milliseconds a zone is ahead of UTC at a moment. An unknown zone counts as UTC. */
export function offsetAt(at: number, timeZone: string): number {
	const zone = zoneOf(timeZone);
	if (!zone) return 0;
	const block = blockAt(zone, Math.floor(at / BLOCK));
	return at < block.at ? block.before : block.after;
}

/** The moments in [from, to) at which a zone's offset changes, with the offsets around them (ms). */
export function transitions(timeZone: string, from: number, to: number): { at: number; before: number; after: number }[] {
	const zone = zoneOf(timeZone);
	const out: Block[] = [];
	if (!zone) return out;
	for (let i = Math.floor(from / BLOCK); i * BLOCK < to; i++) {
		const block = blockAt(zone, i);
		if (block.at >= from && block.at < to) out.push(block);
	}
	return out;
}

// ---------- Local time as text ----------

/** Minutes on the wall clock since 1970-01-01T00:00 of "YYYY-MM-DDTHH:MM" (or of a date's midnight). */
export function wallMinutes(local: string): number {
	const date = parseIso(local.slice(0, 10));
	if (!date) throw new RangeError(`Not a local time: ${local}`);
	return toDayNumber("gregorian", date) * 1440 + (local.length > 10 ? Number(local.slice(11, 13)) * 60 + Number(local.slice(14, 16)) : 0);
}

/** The other way: "YYYY-MM-DDTHH:MM". */
export function wallText(minutes: number): string {
	const day = Math.floor(minutes / 1440);
	const rest = minutes - day * 1440;
	const two = (n: number) => String(n).padStart(2, "0");
	return `${toIso(fromDayNumber("gregorian", day))}T${two(Math.floor(rest / 60))}:${two(rest % 60)}`;
}

/**
 * The moment (epoch ms) a wall clock in `timeZone` shows `local` ("YYYY-MM-DDTHH:MM", or a date for its midnight). A time
 * that daylight saving skips moves forward by the gap; one that comes twice is the first. An unknown zone counts as UTC.
 */
export function zonedToEpoch(local: string, timeZone: string): number {
	const wall = wallMinutes(local) * MINUTE;
	const before = offsetAt(wall - 86_400_000, timeZone);
	const after = offsetAt(wall + 86_400_000, timeZone);
	const early = wall - before;
	const late = wall - after;
	return offsetAt(early, timeZone) !== before && offsetAt(late, timeZone) === after ? late : early;
}

/** What a wall clock in `timeZone` shows at a moment: "YYYY-MM-DDTHH:MM". */
export const epochToZoned = (at: number, timeZone: string): string => wallText(Math.floor((at + offsetAt(at, timeZone)) / MINUTE));
