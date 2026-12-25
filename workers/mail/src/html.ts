// Server-side HTML email sanitizer (Cloudflare HTMLRewriter: streaming, no dependencies).
// Policy: NO script ever, NO external CSS (<link>, @import, @font-face), inline <style>/style="" kept, links open in a new
// tab, and every remote image/background is replaced by our own prefetched copy (or dropped) - the client never contacts the sender.

export interface SanitizeCtx {
  /** remote http(s) image URL -> our proxied URL (or null: not prefetched, drop it) */
  img(url: string): string | null;
  /** cid:xxx -> data: URI (or null) */
  cid(cid: string): string | null;
  /** prefetch mode: gather every remote image URL referenced */
  collect?: Set<string>;
}

const REMOVE = "script,iframe,frame,frameset,object,embed,applet,link,meta,base,svg,math,noscript,video,audio,source,track,canvas,input,button,select,textarea,option,optgroup,template,dialog,portal,title,param,bgsound,xml,import";
const SAFE_DATA_IMG = /^data:image\/(png|jpe?g|gif|webp|avif|bmp);base64,[a-z0-9+/=\s]+$/i;
const BLOCK_URL = "data:,"; // inert replacement

function mapUrl(raw: string, ctx: SanitizeCtx): string | null {
  const u = raw.trim().replace(/[\u0000-\u001f\u007f]/g, "");
  if (/^cid:/i.test(u)) return ctx.cid(u.slice(4).replace(/^<|>$/g, ""));
  if (/^data:/i.test(u)) return SAFE_DATA_IMG.test(u) ? u : null;
  if (/^\/\//.test(u)) return mapUrl("https:" + u, ctx);
  if (/^https?:\/\//i.test(u)) { ctx.collect?.add(u); return ctx.img(u); }
  return null;
}

export function sanitizeCss(css: string, ctx: SanitizeCtx): string {
  let s = css.replace(/\/\*[\s\S]*?\*\//g, "").replace(/\\/g, "").replace(/[<>]/g, "");
  s = s.replace(/@(import|charset|namespace)[^;{]*;?/gi, "")
       .replace(/@font-face\s*\{[^}]*\}/gi, "")
       .replace(/@-moz-document[^{]*\{/gi, "@media not all {");
  s = s.replace(/url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*?))\s*\)/gi, (_m, a, b, c) => {
    const mapped = mapUrl(a ?? b ?? c ?? "", ctx);
    return mapped ? `url("${mapped.replace(/"/g, "%22")}")` : `url("${BLOCK_URL}")`;
  });
  s = s.replace(/expression\s*\(/gi, "x(").replace(/(java|vb)script\s*:/gi, "x:").replace(/behavior\s*:/gi, "x:").replace(/-moz-binding\s*:/gi, "x:");
  return s;
}

/** Only real web/mail/phone links survive; javascript:, data:, vbscript:, relative or malformed hrefs are dropped. */
function safeHref(raw: string): string | null {
  const u = raw.trim().replace(/[\t\n\r]/g, "");
  if (/^\/\//.test(u)) return "https:" + u;
  return /^(https?:|mailto:|tel:)/i.test(u) ? u : null;
}

export async function sanitizeHtml(html: string, ctx: SanitizeCtx): Promise<string> {
  let styleBuf = "";
  const rw = new HTMLRewriter()
    .on(REMOVE, { element(el) { el.remove(); } })
    .on("form", { element(el) { el.removeAndKeepContent(); } })
    .on("style", {
      text(t) {
        styleBuf += t.text; t.remove();
        if (t.lastInTextNode) { t.after(sanitizeCss(styleBuf, ctx), { html: true }); styleBuf = ""; }
      },
    })
    .on("*", {
      element(el) {
        for (const [name, value] of [...el.attributes]) { // copy: the live iterator breaks when attributes change
          const n = name.toLowerCase();
          if (n.startsWith("on") || n === "srcdoc" || n === "formaction" || n === "ping" || n === "xlink:href" || n === "srcset" || n === "sizes" || n === "action" || n === "data" || n === "poster" || n === "ismap") el.removeAttribute(name);
          else if (n === "style") el.setAttribute(name, sanitizeCss(value, ctx));
          else if (n === "background") { const m = mapUrl(value, ctx); m ? el.setAttribute(name, m) : el.removeAttribute(name); }
        }
      },
    })
    .on("a", {
      element(el) {
        const h = el.getAttribute("href");
        if (h === null) return;
        const ok = safeHref(h);
        if (!ok) el.removeAttribute("href");
        else { el.setAttribute("href", ok); el.setAttribute("target", "_blank"); el.setAttribute("rel", "noopener noreferrer nofollow"); }
        el.removeAttribute("download");
      },
    })
    .on("area", { element(el) { el.removeAttribute("href"); } })
    .on("img", {
      element(el) {
        const src = el.getAttribute("src");
        el.removeAttribute("loading");
        el.setAttribute("referrerpolicy", "no-referrer");
        if (src === null) return;
        const m = mapUrl(src, ctx);
        if (m) el.setAttribute("src", m);
        else { el.removeAttribute("src"); el.setAttribute("data-blocked", "1"); }
      },
    });
  const out = rw.transform(new Response(html, { headers: { "content-type": "text/html; charset=utf-8" } }));
  return out.text();
}

/** Wrap a sanitized fragment/document for display in the sandboxed iframe (CSP is added by the client). */
export const EMAIL_BASE_CSS = "<style>html{-webkit-text-size-adjust:100%}body{margin:12px;word-wrap:break-word;overflow-wrap:anywhere}img{max-width:100%;height:auto}</style>";
