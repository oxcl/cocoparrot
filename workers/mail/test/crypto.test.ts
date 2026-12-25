import { describe, it, expect } from "vitest";
import { buildRaw, extractBodies } from "../src/mime";

// base64 / signed tokens / AES-GCM are tested in @coco/worker-kit.

describe("mime", () => {
  it("builds a UTF-8 message with injection-safe headers", () => {
    const raw = buildRaw({ from: "me@x.com", to: "a@b.c\r\nBcc: evil@x.com", subject: "héllo\r\nX: y", text: "body ✓" });
    const s = atob(raw.replace(/-/g, "+").replace(/_/g, "/"));
    expect(s).not.toMatch(/\r\nBcc:/);
    expect(s).toMatch(/Subject: =\?UTF-8\?B\?/);
  });
  it("extracts text, html and attachments", () => {
    const enc = (s: string) => btoa(s).replace(/\+/g, "-").replace(/\//g, "_");
    const r = extractBodies({ mimeType: "multipart/mixed", parts: [
      { mimeType: "text/plain", body: { data: enc("hi") } },
      { mimeType: "text/html", body: { data: enc("<b>hi</b>") } },
      { mimeType: "application/pdf", filename: "a.pdf", body: { attachmentId: "X", size: 3 } },
    ] });
    expect(r.text).toBe("hi"); expect(r.html).toBe("<b>hi</b>"); expect(r.attachments[0].filename).toBe("a.pdf");
  });
});
