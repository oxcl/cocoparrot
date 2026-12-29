import type { Env } from "./types";

export type LiveEvent = { type: "mailbox"; accountId: number; changed?: number; deleted?: number } | { type: "accounts" } | { type: "drafts" };

/**
 * Tells every open screen, web and phone, that something changed; they ask again at once. Nothing polls, so whatever
 * changes what a list, a count or an account shows must end here. Never throws: the change itself has been made.
 */
export async function announce(env: Env, event: LiveEvent) {
  await env.HUB.get(env.HUB.idFromName("main")).fetch("https://hub/notify", { method: "POST", body: JSON.stringify(event) })
    .catch((e) => console.error("announce failed", String(e)));
}

/** The provider refuses this account's login: it needs connecting again, which every open screen says at once. */
export async function needsReconnect(env: Env, accountId: number, error: string) {
  const [first] = await env.DB.batch([
    env.DB.prepare("UPDATE mail_accounts SET status='needs_reconnect' WHERE id=? AND status<>'needs_reconnect'").bind(accountId),
    env.DB.prepare("UPDATE mail_accounts SET last_error=? WHERE id=?").bind(error, accountId),
  ]);
  if (first.meta.changes) await announce(env, { type: "accounts" });
}

/** One Durable Object holds every open browser WebSocket and fans out "mailbox changed" events. */
export class Hub implements DurableObject {
  constructor(private state: DurableObjectState) {
    // Answered by the runtime itself, so an open tab's keep-alive never wakes this object.
    state.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch(req: Request): Promise<Response> {
    const url = new URL(req.url);
    if (url.pathname === "/notify" && req.method === "POST") {
      const msg = await req.text();
      for (const ws of this.state.getWebSockets()) {
        try { ws.send(msg); } catch { /* socket closing */ }
      }
      return new Response("ok");
    }
    if (req.headers.get("Upgrade") !== "websocket") return new Response("expected websocket", { status: 426 });
    const pair = new WebSocketPair();
    this.state.acceptWebSocket(pair[1]);
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  webSocketClose(ws: WebSocket) { ws.close(); }
}
