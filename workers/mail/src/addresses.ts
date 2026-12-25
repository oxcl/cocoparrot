// Who a From, To, Cc or Bcc field names, and who an answer goes to: one reading of them for every provider and client.
import { base64 } from "@coco/worker-kit";

export interface Address { name: string; address: string }

/** The parts of an address list. A comma inside "quotes", <brackets> or (comments) doesn't end one ("Doe, Jane" <jane@x.org>). */
function split(list: string): string[] {
  const out: string[] = [];
  let part = "", quoted = false, angle = false, depth = 0;
  for (let i = 0; i < list.length; i++) {
    const ch = list[i];
    if (quoted) {
      part += ch;
      if (ch === "\\" && i + 1 < list.length) part += list[++i];
      else if (ch === '"') quoted = false;
      continue;
    }
    if (ch === '"') quoted = true;
    else if (ch === "<") angle = true;
    else if (ch === ">") angle = false;
    else if (ch === "(") depth++;
    else if (ch === ")") depth = Math.max(0, depth - 1);
    if ((ch === "," || ch === ";") && !angle && !depth) { out.push(part); part = ""; }
    else part += ch;
  }
  out.push(part);
  return out.map((p) => p.trim()).filter(Boolean);
}

/** Every address of a field, with its name ("" when it has none). What holds no address keeps its text as `address`. */
export function parseAddresses(list?: string | null): Address[] {
  return split((list ?? "").replace(/[\r\n]+/g, " ")).map((part) => {
    const m = /^(.*)<([^<>]*)>[^<>]*$/.exec(part); // the last <…>: a name may hold a false one
    if (!m) return { name: "", address: part.replace(/\([^)]*\)/g, "").trim() };
    return { name: m[1].trim().replace(/^"([\s\S]*)"$/, "$1").replace(/\\(.)/g, "$1").trim(), address: m[2].trim() };
  });
}

export const isAddress = (a: string) => a.length <= 254 && /^[^\s@<>(),;:"\\]+@[^\s@<>(),;:"\\]+\.[^\s@<>(),;:"\\.]+$/.test(a);

/** An address as people read it and a field holds it: `Name <a@b.c>`, quoted where the name needs it. */
export const showAddress = ({ name, address }: Address) =>
  !name || name === address ? address : `${/[()<>@,;:\\".[\]]/.test(name) ? `"${name.replace(/(["\\])/g, "\\$1")}"` : name} <${address}>`;
export const showAddresses = (list: Address[]) => list.map(showAddress).join(", ");

/** A field for a mail's header: names that aren't plain ASCII are encoded (RFC 2047), the addresses never. */
export const headerAddresses = (list?: string) =>
  parseAddresses(list).map((a) => (/^[\x20-\x7e]*$/.test(a.name) ? showAddress(a) : `=?UTF-8?B?${base64(a.name)}?= <${a.address}>`)).join(",\r\n ");

/** Everyone a mail is to be sent to. Throws, naming the first that is no address. */
export function recipients(b: { to?: string | null; cc?: string | null; bcc?: string | null }) {
  const [to, cc, bcc] = [b.to, b.cc, b.bcc].map(parseAddresses);
  const wrong = [...to, ...cc, ...bcc].find((a) => !isAddress(a.address));
  if (wrong) throw new Error(`"${showAddress(wrong)}" is not an email address`);
  if (!to.length && !cc.length && !bcc.length) throw new Error("no recipient");
  return { to, cc, bcc };
}

export interface ReplyTo { to: string; all: { to: string; cc: string } | null }

/**
 * Who an answer to a mail goes to: where its sender asks for answers (Reply-To), else the sender; for a mail sent from this
 * very account (`own`), the people it went to. `all` is everyone on it but oneself (`mine`, all of one's accounts), or null
 * when that is nobody more. An own domain is an account as a whole: all its addresses are one's own.
 */
export function replyTo(m: { from?: string; replyTo?: string; to?: string; cc?: string }, own: string, mine: string[]): ReplyTo {
  const at = (accounts: string[]) => {
    const names = new Set(accounts.map((a) => a.toLowerCase()));
    return (a: Address) => names.has(a.address.toLowerCase()) || names.has(a.address.split("@").at(-1)!.toLowerCase());
  };
  const isOwn = at([own]), isMine = at(mine);
  const real = (list?: string) => parseAddresses(list).filter((a) => a.address.includes("@"));
  const once = (list: Address[], but: Address[] = []) => {
    const seen = new Set(but.map((a) => a.address.toLowerCase()));
    return list.filter((a) => !seen.has(a.address.toLowerCase()) && seen.add(a.address.toLowerCase()));
  };
  const from = real(m.from), asked = real(m.replyTo);
  const sentByMe = from.length > 0 && from.every(isOwn);
  const to = once(sentByMe ? real(m.to) : asked.length ? asked : from);
  const main = to.length ? to : from; // sent only to hidden recipients
  const others = once([...(sentByMe ? [] : real(m.to)), ...real(m.cc)].filter((a) => !isMine(a)), main);
  return { to: showAddresses(main), all: main.length + others.length > 1 ? { to: showAddresses(main), cc: showAddresses(others) } : null };
}
