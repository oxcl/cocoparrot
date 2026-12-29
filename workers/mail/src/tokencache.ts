import type { Env } from "./types";
import { encryptString, decryptString } from "@coco/worker-kit";

/** Access tokens live ~1 h; sharing them through D1 saves a 300+ ms refresh on every cold isolate. */
export async function cachedToken(env: Env, id: number): Promise<{ token: string; exp: number } | null> {
  const r = await env.DB.prepare("SELECT at_enc, at_exp FROM mail_accounts WHERE id=?").bind(id).first<{ at_enc: string | null; at_exp: number | null }>();
  if (!r?.at_enc || !r.at_exp || r.at_exp < Date.now() + 120_000) return null;
  try { return { token: await decryptString(env.TOKEN_ENC_KEY, r.at_enc), exp: r.at_exp }; } catch { return null; }
}
export async function storeToken(env: Env, id: number, token: string, exp: number) {
  await env.DB.prepare("UPDATE mail_accounts SET at_enc=?, at_exp=? WHERE id=?").bind(await encryptString(env.TOKEN_ENC_KEY, token), exp, id).run();
}
