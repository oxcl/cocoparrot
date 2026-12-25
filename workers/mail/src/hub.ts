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
