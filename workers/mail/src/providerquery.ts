/**
 * A Coco query (words as typed, docs/SHARED.md §2) in each provider's own search language: Gmail's `q`, Microsoft
 * Graph's `$search` (KQL) or `$filter`, IMAP `SEARCH`. A provider's dates are whole days in its own time zone, so where
 * it can't take an instant the range is widened; `remoteSearch` checks the exact bounds on what comes back.
 */
import type { CocoQuery, DateRange } from "@coco/items";

const DAY_MS = 86_400_000;
const utcDay = (ms: number) => new Date(ms).toISOString().slice(0, 10);

export function gmailQuery(q: CocoQuery, range: DateRange): string {
  const quote = (v: string) => (/\s/.test(v) ? `"${v.replaceAll('"', " ")}"` : v);
  return [
    ...q.terms.map(quote),
    ...q.from.map((v) => `from:${quote(v)}`),
    ...q.to.map((v) => `to:${quote(v)}`),
    ...q.with.map((v) => `{from:${quote(v)} to:${quote(v)}}`),
    q.unread ? "is:unread" : "",
    q.sent ? "in:sent" : "",
    q.received ? "-in:sent -in:draft" : "",
    // Gmail takes epoch seconds; `after:` is exclusive.
    range.from !== null ? `after:${Math.floor(range.from / 1000) - 1}` : "",
    range.to !== null ? `before:${Math.ceil(range.to / 1000)}` : "",
  ].filter(Boolean).join(" ");
}

export function graphSearch(q: CocoQuery, range: DateRange): { path: string; params: Record<string, string> } {
  const path = q.sent ? "/me/mailFolders/sentitems/messages" : "/me/messages";
  const clean = (v: string) => v.replace(/["\\]/g, " ").trim();
  const words = [...q.terms, ...q.from.map((v) => `from:${v}`), ...q.to.map((v) => `to:${v}`), ...q.with.map((v) => `participants:${v}`)]
    .map(clean).filter(Boolean);
  if (words.length) {
    const dates = [range.from !== null ? `received>=${utcDay(range.from)}` : "", range.to !== null ? `received<=${utcDay(range.to)}` : ""];
    // KQL ORs repeated restrictions on one property unless AND is written: two date bounds would match every date.
    return { path, params: { $search: `"${[...words, ...dates].filter(Boolean).join(" AND ")}"` } };
  }
  // $search can't be combined with $filter or $orderby; what is sorted by must come first in the filter.
  const filter = [
    `receivedDateTime ge ${new Date(range.from ?? 0).toISOString()}`,
    range.to !== null ? `receivedDateTime lt ${new Date(range.to).toISOString()}` : "",
    q.unread ? "isRead eq false" : "",
  ].filter(Boolean).join(" and ");
  return { path, params: { $filter: filter, $orderby: "receivedDateTime desc" } };
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const imapDay = (ms: number) => {
  const d = new Date(ms);
  return `${d.getUTCDate()}-${MONTHS[d.getUTCMonth()]}-${d.getUTCFullYear()}`;
};

export function imapCriteria(q: CocoQuery, range: DateRange): string {
  const lit = (x: string) => `"${x.replace(/[\\"\r\n]/g, " ")}"`;
  const criteria = [
    ...q.terms.map((t) => `TEXT ${lit(t)}`),
    ...q.from.map((x) => `FROM ${lit(x)}`),
    ...q.to.map((x) => `TO ${lit(x)}`),
    ...q.with.map((x) => `OR FROM ${lit(x)} TO ${lit(x)}`),
    q.unread ? "UNSEEN" : "",
    range.from !== null ? `SINCE ${imapDay(range.from - DAY_MS)}` : "",
    range.to !== null ? `BEFORE ${imapDay(range.to + DAY_MS)}` : "",
  ].filter(Boolean).join(" ");
  // No criterion (a direction or an account alone) is everything in the chosen folders.
  return criteria || "ALL";
}

/** Which folders an IMAP search looks in (by Coco's labels): the direction decides. */
export function imapFoldersFor(q: CocoQuery): string[] {
  return ["INBOX", "ARCHIVE", "SENT"].filter((label) => (q.sent ? label === "SENT" : q.received ? label !== "SENT" : true));
}
