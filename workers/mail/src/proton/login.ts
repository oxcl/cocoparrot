// Interactive Proton login as a small state machine the UI drives: password -> (CAPTCHA) -> (2FA) -> connected.
import type { Env } from "../types";
import { decryptString, encryptString } from "@coco/worker-kit";
import { pmRaw, saveState } from "./api";
import { generateProofs } from "./srp";
import { unlockAll } from "./keys";

export type LoginResult =
  | { status: "ok"; accountId: number; email: string }
  | { status: "captcha"; id: string; url: string }
  | { status: "2fa"; id: string }
  | { status: "error"; message: string };

interface Pending { email: string; password: string; hv?: string; session?: { uid: string; at: string; rt: string } }

const savePending = async (env: Env, id: string, p: Pending) =>
  env.DB.prepare("INSERT OR REPLACE INTO mail_proton_pending (id, payload_enc) VALUES (?,?)").bind(id, await encryptString(env.TOKEN_ENC_KEY, JSON.stringify(p))).run();
const loadPending = async (env: Env, id: string): Promise<Pending | null> => {
  const r = await env.DB.prepare("SELECT payload_enc FROM mail_proton_pending WHERE id=? AND created_at>unixepoch()-3600").bind(id).first<{ payload_enc: string }>();
  return r ? JSON.parse(await decryptString(env.TOKEN_ENC_KEY, r.payload_enc)) : null;
};
export const pendingEmail = async (env: Env, id: string) => (await loadPending(env, id))?.email;

const friendly = (code: number, msg: string) =>
  code === 8002 ? "Proton says the email or password is wrong." :
  code === 2028 ? "Proton has temporarily limited this account after too many attempts. Wait a few hours and try again." :
  `Proton: ${msg} (${code})`;

async function authenticate(env: Env, p: Pending): Promise<LoginResult | { auth: any; pending: Pending }> {
  const user = p.email;
  const info = await pmRaw("/auth/v4/info", { json: { Username: user } });
  if (info.body.Code !== 1000) return { status: "error", message: friendly(info.body.Code, info.body.Error) };
  const proofs = await generateProofs(info.body, p.password);
  const a = await pmRaw("/auth/v4", { json: { Username: user, ClientEphemeral: proofs.clientEphemeral, ClientProof: proofs.clientProof, SRPSession: info.body.SRPSession }, hv: p.hv });
  if (a.body.Code === 9001) {
    const d = a.body.Details ?? {};
    const id = crypto.randomUUID();
    await savePending(env, id, { ...p, hv: d.HumanVerificationToken });
    return { status: "captcha", id, url: d.WebUrl ?? `https://verify.proton.me/?methods=captcha&token=${d.HumanVerificationToken}` };
  }
  if (a.body.Code !== 1000) return { status: "error", message: friendly(a.body.Code, a.body.Error) };
  if (a.body.ServerProof !== proofs.expectedServerProof) return { status: "error", message: "Proton server proof mismatch (aborted for safety)." };
  return { auth: a.body, pending: p };
}

async function finish(env: Env, email: string, password: string, s: { uid: string; at: string; rt: string }, ctx: { waitUntil(p: Promise<unknown>): void }, after: (id: number) => Promise<void>): Promise<LoginResult> {
  const get = async (path: string) => {
    const r = await pmRaw(path, { uid: s.uid, at: s.at });
    if (r.body.Code !== 1000) throw new Error(`proton ${path}: ${r.status} ${r.body.Code} ${r.body.Error}`);
    return r.body;
  };
  const [users, addrs, salts] = await Promise.all([get("/core/v4/users"), get("/core/v4/addresses"), get("/core/v4/keys/salts")]);
  const addresses: any[] = addrs.Addresses ?? [];
  const addrEmail = String((addresses.find((a) => a.Status === 1 && a.Receive) ?? addresses[0])?.Email ?? email).toLowerCase();
  const { pass, keys } = await unlockAll(password, users.User.Keys, salts.KeySalts, addresses.flatMap((a) => a.Keys ?? []));
  const stateEnc = await encryptString(env.TOKEN_ENC_KEY, JSON.stringify({ uid: s.uid, at: s.at, rt: s.rt, pass, keys, born: Date.now(), n: 0 }));
  await env.DB.prepare(
    `INSERT INTO mail_accounts (email, refresh_token_enc, scopes, provider, proton_state, event_id) VALUES (?,?,?,'proton',?,NULL)
     ON CONFLICT(email) DO UPDATE SET proton_state=excluded.proton_state, event_id=NULL, status='ok', last_error=NULL, provider='proton'`,
  ).bind(addrEmail, "-", "proton", stateEnc).run();
  const acc = await env.DB.prepare("SELECT id FROM mail_accounts WHERE email=?").bind(addrEmail).first<{ id: number }>();
  ctx.waitUntil(after(acc!.id).catch((e) => console.error("post-connect setup failed (proton)", e)));
  return { status: "ok", accountId: acc!.id, email: addrEmail };
}

export async function protonLogin(
  env: Env, ctx: { waitUntil(p: Promise<unknown>): void },
  b: { email?: string; password?: string; id?: string; code?: string },
  after: (id: number) => Promise<void>,
): Promise<LoginResult> {
  await env.DB.prepare("DELETE FROM mail_proton_pending WHERE created_at<unixepoch()-3600").run();
  let p: Pending | null;
  if (b.id) {
    p = await loadPending(env, b.id);
    if (!p) return { status: "error", message: "This login expired. Start again." };
  } else {
    if (!b.email || !b.password) return { status: "error", message: "Email and password are required." };
    const email = b.email.trim().toLowerCase();
    p = { email: email.includes("@") ? email : `${email}@proton.me`, password: b.password };
  }

  // 2FA step: the password step already succeeded and its session is waiting for the code
  if (b.id && b.code && p.session) {
    const r = await pmRaw("/auth/v4/2fa", { json: { TwoFactorCode: b.code.replace(/\s+/g, "") }, uid: p.session.uid, at: p.session.at });
    if (r.body.Code !== 1000) return { status: "error", message: r.body.Code === 8002 ? "That 2FA code was not accepted. Try the next one." : friendly(r.body.Code, r.body.Error) };
    await env.DB.prepare("DELETE FROM mail_proton_pending WHERE id=?").bind(b.id).run();
    return finish(env, p.email, p.password, p.session, ctx, after);
  }
  if (b.id && p.session) return { status: "2fa", id: b.id };

  const r = await authenticate(env, p);
  if ("status" in r) return r;
  const a = r.auth;
  const s = { uid: a.UID, at: a.AccessToken, rt: a.RefreshToken };
  const tfa = a["2FA"] ?? {};
  if (tfa.Enabled) {
    if (!(tfa.Enabled & 1)) return { status: "error", message: "This account uses a security key (FIDO2) for 2FA only. Add an authenticator app in Proton settings first." };
    const id = b.id ?? crypto.randomUUID();
    await savePending(env, id, { ...p, session: s });
    return { status: "2fa", id };
  }
  if (b.id) await env.DB.prepare("DELETE FROM mail_proton_pending WHERE id=?").bind(b.id).run();
  return finish(env, p.email, p.password, s, ctx, after);
}
