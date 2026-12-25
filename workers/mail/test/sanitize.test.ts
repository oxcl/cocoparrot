// Runs src/html.ts inside workerd (the vitest Workers pool), so HTMLRewriter behaves exactly as in production.
import { describe, it, expect } from "vitest";
import { sanitizeHtml, type SanitizeCtx } from "../src/html";

async function run(html: string) {
  const seen = new Set<string>();
  const ctx: SanitizeCtx = {
    collect: seen,
    img: (u) => (u.includes("known.example") ? "https://mail.test/img/TOKEN" : null),
    cid: (c) => (c === "logo" ? "data:image/png;base64,AAAA" : null),
  };
  return { out: await sanitizeHtml(html, ctx), collected: [...seen] };
}

type Out = Awaited<ReturnType<typeof run>>;
const cases: [string, string, (o: Out) => boolean][] = [
  ["script/handlers", '<p onclick="x()">hi</p><script>alert(1)</script><img src=x onerror=alert(1)>', (o) => !/script|onclick|onerror/i.test(o.out)],
  ["js href", '<a href="javascript:alert(1)">x</a><a href=" JaVa\tScript:alert(1)">y</a>', (o) => !/javascript/i.test(o.out.replace(/\s/g, "")) && !/href=/.test(o.out)],
  ["good link", '<a href="https://example.com/a?b=1">ok</a>', (o) => /href="https:\/\/example.com\/a\?b=1"/.test(o.out) && /target="_blank"/.test(o.out) && /noopener/.test(o.out)],
  ["external css", '<link rel="stylesheet" href="https://evil/x.css"><style>@import url(https://evil/y.css);p{color:red}</style><p>t</p>', (o) => !/link|@import|evil/.test(o.out) && /color:red/.test(o.out)],
  ["inline style kept", '<p style="color:#123;font-weight:bold">x</p>', (o) => /color:#123/.test(o.out)],
  ["css url tracking", '<div style="background:url(https://tracker.evil/p.gif)">x</div><style>.a{background-image:url("https://t2.evil/q.png")}</style>', (o) => !/tracker\.evil|t2\.evil/.test(o.out) && o.collected.length === 2],
  ["css escapes", '<div style="background:\\75rl(https://evil/z.png)">x</div>', (o) => !/evil/.test(o.out) || !/url\(https/.test(o.out)],
  ["css expression", '<div style="width:expression(alert(1))">x</div>', (o) => !/expression/i.test(o.out)],
  ["remote img -> proxy", '<img src="https://known.example/a.png"><img src="https://unknown.example/b.png">', (o) => /src="https:\/\/mail.test\/img\/TOKEN"/.test(o.out) && !/unknown\.example/.test(o.out) && o.collected.length === 2],
  ["cid img", '<img src="cid:logo"><img src="cid:other">', (o) => /data:image\/png;base64,AAAA/.test(o.out) && !/cid:/.test(o.out)],
  ["svg data img blocked", '<img src="data:image/svg+xml;base64,PHN2Zz4=">', (o) => !/svg/.test(o.out)],
  ["iframe/object/form", '<iframe src="https://x"></iframe><object data="x"></object><form action="https://evil"><input name=a>text</form>', (o) => !/iframe|object|input|evil/.test(o.out) && /text/.test(o.out)],
  ["meta refresh/base", '<meta http-equiv="refresh" content="0;url=https://evil"><base href="https://evil/">x', (o) => !/meta|base|evil/.test(o.out)],
  ["svg onload", '<svg onload="alert(1)"><circle/></svg>ok', (o) => !/svg|onload/.test(o.out) && /ok/.test(o.out)],
  ["srcset/background attr", '<img srcset="https://evil/a.png 1x" src="https://known.example/q.png"><table background="https://evil/bg.png"><tr><td>x</td></tr></table>', (o) => !/srcset|evil/.test(o.out)],
  ["style tag breakout", '<style>p{color:red}</style><script>x</script><style>a{}</style>', (o) => !/script/.test(o.out)],
  ["media queries kept", '<style>@media (max-width:600px){.a{width:100%}}</style>', (o) => /@media/.test(o.out)],
];

describe("sanitizeHtml", () => {
  for (const [name, html, ok] of cases) {
    it(name, async () => {
      const o = await run(html);
      expect(ok(o), o.out).toBe(true);
    });
  }
});
