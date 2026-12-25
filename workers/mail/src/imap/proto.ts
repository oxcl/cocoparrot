// IMAP response tokenizer + the small subset of commands Cocomail needs.
import { base64 } from "@coco/worker-kit";
import { Conn, type Seg, type Security } from "./conn";

export type Tok = string | null | Uint8Array | Tok[];
const te = new TextEncoder();

/** Parse one response (segments = text lines interleaved with literal bytes) into tokens. */
export function tokenize(segs: Seg[]): Tok[] {
  let si = 0, ci = 0;
  const cur = () => segs[si];
  const peek = (): string | undefined => { const s = cur(); return typeof s === "string" ? s[ci] : undefined; };
  const skipWs = () => { while (peek() === " ") ci++; };
  function value(): Tok | undefined {
    skipWs();
    const s = cur();
    if (s === undefined) return undefined;
    if (s instanceof Uint8Array) { si++; ci = 0; return s; }
    if (ci >= s.length) { si++; ci = 0; return value(); }
    const c = s[ci];
    if (c === "(") { ci++; const l: Tok[] = []; for (;;) { skipWs(); if (peek() === ")") { ci++; return l; } const v = value(); if (v === undefined) return l; l.push(v); } }
    if (c === '"') { ci++; let out = ""; for (;;) { const ch = (cur() as string)[ci++]; if (ch === undefined) break; if (ch === "\\") out += (cur() as string)[ci++]; else if (ch === '"') break; else out += ch; } return out; }
    let a = "", depth = 0;
    for (;;) {
      const ch = peek();
      if (ch === undefined) break;
      if (ch === "[") depth++;
      if (ch === "]") depth = Math.max(0, depth - 1);
      if (depth === 0 && (ch === " " || ch === "(" || ch === ")")) break;
      if (depth > 0 && ch === "(") { /* inside [...] parens belong to the atom */ }
      a += ch; ci++;
    }
    if (a === "") { ci++; return ""; }
    if (/^\{\d+\+?\}$/.test(a) && segs[si + 1] instanceof Uint8Array) { const bytes = segs[si + 1] as Uint8Array; si += 2; ci = 0; return bytes; } // literal follows this line
    return a.toUpperCase() === "NIL" ? null : a;
  }
  const out: Tok[] = [];
  for (;;) { const v = value(); if (v === undefined) break; out.push(v); }
  return out;
}

export interface Reply { status: "OK" | "NO" | "BAD"; text: string; untagged: Seg[][] }

export class Imap {
  private n = 0;
  caps = new Set<string>();
  constructor(private c: Conn) {}

  static async open(host: string, port: number, security: Security): Promise<Imap> {
    const c = new Conn(host, port, security);
    const im = new Imap(c);
    const greet = await c.readLine();
    if (!/^\* (OK|PREAUTH)/i.test(greet)) throw new Error(`unexpected IMAP greeting: ${greet.slice(0, 80)}`);
    if (security === "starttls") {
      const r = await im.cmd("STARTTLS");
      if (r.status !== "OK") throw new Error("server refused STARTTLS");
      await c.startTls();
    }
    await im.capability();
    return im;
  }

  private async readResponse(): Promise<Seg[]> {
    const segs: Seg[] = [];
    for (;;) {
      const line = await this.c.readLine();
      segs.push(line);
      const m = /\{(\d+)\+?\}$/.exec(line);
      if (!m) return segs;
      segs.push(await this.c.readBytes(Number(m[1])));
    }
  }

  async cmd(command: string, literal?: Uint8Array): Promise<Reply> {
    const tag = `a${++this.n}`;
    if (literal) {
      // synchronising literal: command ends with {n}; wait for "+" then send the bytes
      await this.c.write(`${tag} ${command}\r\n`);
      const cont = await this.c.readLine();
      if (!cont.startsWith("+")) throw new Error(`server rejected literal: ${cont.slice(0, 80)}`);
      await this.c.write(literal); await this.c.write("\r\n");
    } else await this.c.write(`${tag} ${command}\r\n`);
    const untagged: Seg[][] = [];
    for (;;) {
      const segs = await this.readResponse();
      const first = segs[0] as string;
      if (first.startsWith(tag + " ")) {
        const m = /^\S+ (OK|NO|BAD)\s*(.*)$/i.exec(first);
        return { status: (m?.[1].toUpperCase() ?? "BAD") as Reply["status"], text: m?.[2] ?? first, untagged };
      }
      untagged.push(segs);
    }
  }
  private ok = async (command: string, literal?: Uint8Array) => {
    const r = await this.cmd(command, literal);
    if (r.status !== "OK") throw new Error(`IMAP ${command.split(" ")[0]} failed: ${r.status} ${r.text}`.slice(0, 200));
    return r;
  };

  async capability() {
    const r = await this.ok("CAPABILITY");
    this.caps = new Set(r.untagged.map((s) => (s[0] as string)).filter((l) => /^\* CAPABILITY/i.test(l)).flatMap((l) => l.split(" ").slice(2).map((x) => x.toUpperCase())));
  }

  async login(user: string, pass: string) {
    // AUTHENTICATE PLAIN handles any password characters; LOGIN is the fallback
    if (this.caps.has("AUTH=PLAIN") || !this.caps.has("LOGINDISABLED")) {
      const ir = base64(`\0${user}\0${pass}`);
      if (this.caps.has("SASL-IR")) {
        const r = await this.cmd(`AUTHENTICATE PLAIN ${ir}`);
        if (r.status === "OK") { await this.capability(); return; }
        throw new Error(`login failed: ${r.text}`.slice(0, 160));
      }
    }
    const q = (s: string) => `"${s.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`;
    if (/[\r\n]/.test(user + pass)) throw new Error("invalid characters in credentials");
    const r = await this.cmd(`LOGIN ${q(user)} ${q(pass)}`);
    if (r.status !== "OK") throw new Error(`login failed: ${r.text}`.slice(0, 160));
    await this.capability();
  }

  async list(): Promise<{ name: string; attrs: string[] }[]> {
    const r = await this.ok('LIST "" "*"');
    const out: { name: string; attrs: string[] }[] = [];
    for (const u of r.untagged) {
      const t = tokenize(u);
      if (t[1] !== "LIST" && String(t[1]).toUpperCase() !== "LIST") continue;
      const name = t[4];
      if (typeof name === "string") out.push({ name: decodeMailboxName(name), attrs: (t[2] as string[]).map((a) => a.toLowerCase()) });
      else if (name instanceof Uint8Array) out.push({ name: decodeMailboxName(new TextDecoder().decode(name)), attrs: (t[2] as string[]).map((a) => a.toLowerCase()) });
    }
    return out;
  }

  async status(mailbox: string) {
    const r = await this.ok(`STATUS ${quoteMbox(mailbox)} (MESSAGES UIDNEXT UIDVALIDITY UNSEEN)`);
    const t = r.untagged.map(tokenize).find((x) => String(x[1]).toUpperCase() === "STATUS");
    const l = (t?.[3] ?? []) as Tok[]; const o: Record<string, number> = {};
    for (let i = 0; i + 1 < l.length; i += 2) o[String(l[i]).toUpperCase()] = Number(l[i + 1]);
    return { messages: o.MESSAGES ?? 0, uidnext: o.UIDNEXT ?? 1, uidvalidity: o.UIDVALIDITY ?? 0, unseen: o.UNSEEN ?? 0 };
  }

  async select(mailbox: string, readOnly = false) {
    const r = await this.ok(`${readOnly ? "EXAMINE" : "SELECT"} ${quoteMbox(mailbox)}`);
    let uv = 0, exists = 0;
    for (const u of r.untagged) { const line = u[0] as string; let m; if ((m = /UIDVALIDITY (\d+)/i.exec(line))) uv = +m[1]; if ((m = /^\* (\d+) EXISTS/i.exec(line))) exists = +m[1]; }
    return { uidvalidity: uv, exists };
  }

  /** FETCH (by sequence set or UID set) -> [{uid, flags, internalDate, size, header, body}] */
  async fetch(set: string, items: string, byUid: boolean) {
    const r = await this.ok(`${byUid ? "UID " : ""}FETCH ${set} ${items}`);
    const out: FetchItem[] = [];
    for (const u of r.untagged) {
      const t = tokenize(u);
      if (String(t[2]).toUpperCase() !== "FETCH" || !Array.isArray(t[3])) continue;
      const it: FetchItem = { uid: 0, flags: [] };
      const l = t[3] as Tok[];
      for (let i = 0; i + 1 < l.length; i += 2) {
        const k = String(l[i]).toUpperCase(), v = l[i + 1];
        if (k === "UID") it.uid = Number(v);
        else if (k === "FLAGS") it.flags = (v as string[]).map((f) => f.toLowerCase());
        else if (k === "INTERNALDATE") it.internalDate = Date.parse(String(v).replace(/^(\d+)-(\w+)-(\d+)/, "$1 $2 $3")) || 0;
        else if (k === "RFC822.SIZE") it.size = Number(v);
        else if (k.startsWith("BODY[")) it.body = v instanceof Uint8Array ? v : te.encode(String(v ?? ""));
      }
      if (it.uid) out.push(it);
    }
    return out;
  }
  async search(criteria: string): Promise<number[]> {
    const r = await this.ok(`UID SEARCH ${criteria}`);
    return r.untagged.flatMap((u) => /^\* SEARCH/i.test(u[0] as string) ? (u[0] as string).split(" ").slice(2).map(Number).filter(Boolean) : []);
  }
  store(uid: number, op: "+FLAGS.SILENT" | "-FLAGS.SILENT", flags: string[]) { return this.ok(`UID STORE ${uid} ${op} (${flags.join(" ")})`); }
  /** Where the message is now, when the server says so (UIDPLUS). */
  async move(uid: number, dest: string): Promise<{ uidvalidity: number; uid: number } | null> {
    const where = (r: unknown) => { const m = /COPYUID (\d+) \d+ (\d+)\]/i.exec(JSON.stringify(r)); return m ? { uidvalidity: Number(m[1]), uid: Number(m[2]) } : null; };
    if (this.caps.has("MOVE")) return where(await this.ok(`UID MOVE ${uid} ${quoteMbox(dest)}`));
    const at = where(await this.ok(`UID COPY ${uid} ${quoteMbox(dest)}`));
    await this.store(uid, "+FLAGS.SILENT", ["\\Deleted"]);
    if (this.caps.has("UIDPLUS")) await this.ok(`UID EXPUNGE ${uid}`); else await this.ok("EXPUNGE");
    return at;
  }
  append(mailbox: string, flags: string[], raw: Uint8Array) { return this.ok(`APPEND ${quoteMbox(mailbox)} (${flags.join(" ")}) {${raw.length}}`, raw); }
  async logout() { try { await this.cmd("LOGOUT"); } catch { /* ignore */ } await this.c.close(); }
}

export interface FetchItem { uid: number; flags: string[]; internalDate?: number; size?: number; body?: Uint8Array }

// Mailbox names are modified UTF-7 on the wire.
export function quoteMbox(name: string) { return `"${encodeMailboxName(name).replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`; }
export function encodeMailboxName(s: string) {
  return s.replace(/&/g, "&-").replace(/[^\x20-\x7e]+/g, (run) => {
    const u16 = new Uint8Array(run.length * 2);
    for (let i = 0; i < run.length; i++) { u16[i * 2] = run.charCodeAt(i) >> 8; u16[i * 2 + 1] = run.charCodeAt(i) & 255; }
    return "&" + btoa(String.fromCharCode(...u16)).replace(/=+$/, "").replace(/\//g, ",") + "-";
  });
}
export function decodeMailboxName(s: string) {
  return s.replace(/&([^-]*)-/g, (_m, b64: string) => {
    if (!b64) return "&";
    const bin = atob(b64.replace(/,/g, "/") + "=".repeat((4 - (b64.length % 4)) % 4));
    let out = ""; for (let i = 0; i + 1 < bin.length; i += 2) out += String.fromCharCode((bin.charCodeAt(i) << 8) | bin.charCodeAt(i + 1));
    return out;
  });
}
