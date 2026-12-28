import type { Env } from "./types";
import { noticePush } from "@coco/items";
import { notifyOwner } from "./push";

const GiB = 1024 ** 3;
export const warnLimit = (env: Env) => Number(env.STORAGE_WARN_BYTES) || 3 * GiB;

/** Count bytes written to R2 (mail bodies, cached images). Pushes a one-time warning when the total first crosses the limit. */
export async function addBytes(env: Env, kind: "mail" | "images", n: number) {
  if (n <= 0) return;
  await env.DB.prepare("INSERT INTO mail_counters (key,n) VALUES (?,?) ON CONFLICT(key) DO UPDATE SET n=n+excluded.n").bind(kind, n).run();
  const t = await totalBytes(env);
  if (t >= warnLimit(env)) {
    const first = await env.DB.prepare("UPDATE mail_counters SET flag=1 WHERE key='mail' AND flag=0").run();
    if (first.meta.changes) await notifyOwner(env, noticePush("mail", "storage", `Cocomail storage is ${(t / GiB).toFixed(1)} GB (warning limit ${(warnLimit(env) / GiB).toFixed(1)} GB).`)).catch(() => {});
  }
}

export async function totalBytes(env: Env): Promise<number> {
  const r = await env.DB.prepare("SELECT SUM(n) AS t FROM mail_counters WHERE key IN ('mail','images')").first<{ t: number | null }>();
  return r?.t ?? 0;
}

export async function notices(env: Env) {
  const t = await totalBytes(env), limit = warnLimit(env);
  const out: { id: string; level: "warn"; message: string; bytes?: number; limit?: number }[] = [];
  if (t >= limit) out.push({ id: "storage", level: "warn", message: `Stored mail and images use ${(t / GiB).toFixed(1)} GB (warning at ${(limit / GiB).toFixed(1)} GB). Old disposable mail can be cleaned up.`, bytes: t, limit });
  return out;
}
