import { base64 } from "@coco/worker-kit";
import { Conn, type Security } from "./conn";

export interface SmtpCfg { host: string; port: number; security: Security; user: string; pass: string }

async function reply(c: Conn): Promise<{ code: number; lines: string[] }> {
  const lines: string[] = [];
  for (;;) {
    const l = await c.readLine(); lines.push(l);
    if (/^\d{3} /.test(l) || /^\d{3}$/.test(l)) return { code: Number(l.slice(0, 3)), lines };
  }
}
async function expect(c: Conn, ok: number[], what: string) {
  const r = await reply(c);
  if (!ok.includes(r.code)) throw new Error(`SMTP ${what} failed: ${r.lines.join(" ").slice(0, 200)}`);
  return r;
}

const addrOnly = (a: string) => (/<([^>]+)>/.exec(a)?.[1] ?? a).trim();

/** Send a finished RFC 5322 message (CRLF text, no Bcc header) to `rcpt` through the user's own SMTP server. */
export async function smtpSend(cfg: SmtpCfg, from: string, rcpt: string[], raw: string) {
  const c = new Conn(cfg.host, cfg.port, cfg.security);
  try {
    await expect(c, [220], "greeting");
    const ehlo = async () => { await c.write("EHLO cocomail.local\r\n"); return (await expect(c, [250], "EHLO")).lines.map((l) => l.slice(4).toUpperCase()); };
    let caps = await ehlo();
    if (cfg.security === "starttls") { await c.write("STARTTLS\r\n"); await expect(c, [220], "STARTTLS"); await c.startTls(); caps = await ehlo(); }
    if (cfg.user) {
      const auth = caps.find((x) => x.startsWith("AUTH")) ?? "";
      if (auth.includes("PLAIN") || !auth) {
        const t = base64(`\0${cfg.user}\0${cfg.pass}`);
        await c.write(`AUTH PLAIN ${t}\r\n`); await expect(c, [235], "AUTH");
      } else if (auth.includes("LOGIN")) {
        const e = (s: string) => base64(s);
        await c.write("AUTH LOGIN\r\n"); await expect(c, [334], "AUTH"); await c.write(e(cfg.user) + "\r\n"); await expect(c, [334], "AUTH"); await c.write(e(cfg.pass) + "\r\n"); await expect(c, [235], "AUTH");
      } else throw new Error("SMTP server offers no supported login method");
    }
    await c.write(`MAIL FROM:<${addrOnly(from)}>\r\n`); await expect(c, [250], "MAIL FROM");
    for (const r of rcpt) { await c.write(`RCPT TO:<${addrOnly(r)}>\r\n`); await expect(c, [250, 251], `RCPT ${addrOnly(r)}`); }
    await c.write("DATA\r\n"); await expect(c, [354], "DATA");
    const body = raw.replace(/\r?\n/g, "\r\n").replace(/^\./gm, "..");
    await c.write(body + (body.endsWith("\r\n") ? "" : "\r\n") + ".\r\n");
    await expect(c, [250], "message");
    await c.write("QUIT\r\n");
  } finally { await c.close(); }
}
