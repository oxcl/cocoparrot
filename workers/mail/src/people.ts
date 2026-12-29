// The people someone writes to and hears from, for the suggestions while an address is typed.
import { isAddress, parseAddresses } from "./addresses";
import { accountClause, type Principal } from "./keys";
import { labelsOf, unrest } from "./rows";
import type { Env } from "./types";

const MAILS = 3000, PEOPLE = 1000;
/** Nobody reads what is sent there. */
const MACHINE = /^(no-?reply|do-?not-?reply|bounces?|mailer-daemon|notifications?)\b|[-+._](no-?reply|bounces?)@/i;

/** Everyone in the newest mail the caller may read, those written to most first. A client keeps the list and searches it itself. */
export async function contacts(env: Env, p: Principal): Promise<{ name: string; address: string }[]> {
  const { results } = await env.DB.prepare(
    `SELECT m.subject, m.from_addr, m.to_addr, m.labels FROM mail_messages m WHERE m.labels NOT LIKE '%"SPAM"%' AND m.labels NOT LIKE '%"TRASH"%'${accountClause(p, "m.account_id")}
     ORDER BY m.internal_date DESC LIMIT ${MAILS}`).all<{ subject: null; from_addr: string | null; to_addr: string | null; labels: string }>();
  const own = new Set((await env.DB.prepare("SELECT email FROM mail_accounts").all<{ email: string }>()).results.map((a) => a.email.toLowerCase()));
  const known = new Map<string, { name: string; address: string; score: number }>();
  for (const m of await unrest(env, results.map((r) => ({ ...r, subject: null })))) {
    const labels = labelsOf(m.labels), sent = labels.includes("SENT");
    if (labels.includes("DRAFT")) continue;
    for (const { name, address } of parseAddresses(sent ? m.to_addr : m.from_addr)) {
      const key = address.toLowerCase();
      if (!isAddress(address) || own.has(key) || MACHINE.test(key)) continue;
      const one = known.get(key) ?? { name: "", address: key, score: 0 };
      one.name ||= name === address ? "" : name; // the newest name they had
      one.score += sent ? 10 : 1;
      known.set(key, one);
    }
  }
  return [...known.values()].sort((a, b) => b.score - a.score).slice(0, PEOPLE).map(({ name, address }) => ({ name, address }));
}
