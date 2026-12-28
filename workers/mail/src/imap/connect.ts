import type { Env } from "../types";
import type { Security } from "./conn";
import { open, sealCfg, type ImapCfg } from "./mailbox";

// Well-known providers; anything else is guessed as imap.<domain> / smtp.<domain>.
const PRESETS: Record<string, { imap: string; smtp: string; appendSent: boolean }> = {
  "gmail.com": { imap: "imap.gmail.com", smtp: "smtp.gmail.com", appendSent: false },
  "googlemail.com": { imap: "imap.gmail.com", smtp: "smtp.gmail.com", appendSent: false },
  "outlook.com": { imap: "outlook.office365.com", smtp: "smtp.office365.com", appendSent: false },
  "hotmail.com": { imap: "outlook.office365.com", smtp: "smtp.office365.com", appendSent: false },
  "live.com": { imap: "outlook.office365.com", smtp: "smtp.office365.com", appendSent: false },
  "yahoo.com": { imap: "imap.mail.yahoo.com", smtp: "smtp.mail.yahoo.com", appendSent: false },
  "icloud.com": { imap: "imap.mail.me.com", smtp: "smtp.mail.me.com", appendSent: false },
  "me.com": { imap: "imap.mail.me.com", smtp: "smtp.mail.me.com", appendSent: false },
  "fastmail.com": { imap: "imap.fastmail.com", smtp: "smtp.fastmail.com", appendSent: false },
  "zoho.com": { imap: "imap.zoho.com", smtp: "smtp.zoho.com", appendSent: false },
  "gmx.com": { imap: "imap.gmx.com", smtp: "mail.gmx.com", appendSent: true },
  "gmx.net": { imap: "imap.gmx.net", smtp: "mail.gmx.net", appendSent: true },
};

export interface ConnectIn {
  email?: string; password?: string; username?: string;
  host?: string; port?: number; security?: Security;
  smtpHost?: string; smtpPort?: number; smtpSecurity?: Security; appendSent?: boolean;
}

const okHost = (h: string) => /^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$/i.test(h) && h.length < 254;
const sec = (s: unknown, d: Security): Security => (s === "tls" || s === "starttls" || s === "none" ? s : d);

export async function imapConnect(env: Env, b: ConnectIn, after: (id: number) => Promise<void>, ctx: { waitUntil(p: Promise<unknown>): void }) {
  const email = (b.email ?? "").trim().toLowerCase();
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) return { status: "error" as const, message: "Enter a valid email address." };
  if (!b.password) return { status: "error" as const, message: "Password (or app password) is required." };
  const domain = email.split("@")[1];
  const pre = PRESETS[domain];
  const host = (b.host?.trim() || pre?.imap || `imap.${domain}`).toLowerCase();
  const smtpHost = (b.smtpHost?.trim() || pre?.smtp || `smtp.${domain}`).toLowerCase();
  if (!okHost(host) || !okHost(smtpHost)) return { status: "error" as const, message: "Invalid server name." };
  const port = b.port ?? (b.security === "tls" || !b.security ? 993 : 143);
  const security = sec(b.security, port === 143 ? "starttls" : "tls");
  const smtpPort = b.smtpPort ?? 465;
  const user = b.username?.trim() || email;
  const cfg: ImapCfg = {
    host, port, security, user, pass: b.password,
    smtp: { host: smtpHost, port: smtpPort, security: sec(b.smtpSecurity, smtpPort === 465 ? "tls" : "starttls"), user, pass: b.password },
    appendSent: b.appendSent ?? pre?.appendSent ?? true,
  };
  if (cfg.smtp.port === 25 && !b.smtpSecurity) cfg.smtp.security = "starttls";
  try {
    const im = await open(cfg);
    try { if (!(await im.list()).length) return { status: "error" as const, message: "Logged in, but the server lists no folders." }; } finally { await im.logout(); }
  } catch (e) {
    return { status: "error" as const, message: `Could not connect to ${host}:${port}: ${String((e as Error).message).slice(0, 160)}. Gmail/Outlook/Yahoo need an app password.` };
  }
  const ex = await env.DB.prepare("SELECT provider FROM mail_accounts WHERE email=?").bind(email).first<{ provider: string }>();
  if (ex && ex.provider !== "imap") return { status: "error" as const, message: `${email} is already connected via ${ex.provider}. Remove it first to use IMAP instead.` };
  const enc = await sealCfg(env, cfg);
  await env.DB.prepare(
    `INSERT INTO mail_accounts (email, refresh_token_enc, provider, imap_config, imap_state, status, last_error) VALUES (?,?,?,?,NULL,'ok',NULL)
     ON CONFLICT(email) DO UPDATE SET provider='imap', imap_config=excluded.imap_config, imap_state=NULL, status='ok', last_error=NULL`,
  ).bind(email, "-", "imap", enc).run();
  const acc = await env.DB.prepare("SELECT id FROM mail_accounts WHERE email=?").bind(email).first<{ id: number }>();
  ctx.waitUntil(after(acc!.id).catch((e) => console.error("post-connect setup failed (imap)", e)));
  return { status: "ok" as const, accountId: acc!.id, email };
}
