// Mails as they arrive, one of each kind that has its own difficulties.

/** A table newsletter: hidden preheader, own styles, buttons, a block for phones only, a tracking pixel, a footer. */
export const NEWSLETTER = `<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Transitional//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd">
<html xmlns="http://www.w3.org/1999/xhtml">
<head>
<title>Summer sale</title>
<style type="text/css">
  body { margin:0 } .btn > a { color:#fff }
  .preview, td.desktop-only { display:none !important; }
  .mobile { display:none }
  @media only screen and (max-width:600px) { .mobile { display:block !important } .wide { display:none !important } }
</style>
</head>
<body style="background:#f4f4f4">
<div style="display:none;font-size:1px;color:#f4f4f4;line-height:1px;max-height:0;max-width:0;opacity:0;overflow:hidden">Secret preheader for the list &#8199;&#847;&zwnj;&nbsp;</div>
<span class="preview">Another preview text</span>
<table role="presentation" width="600" cellpadding="0" cellspacing="0" align="center">
  <tr><td class="wide" style="padding:20px"><img src="https://img.example/logo.png?a=1&amp;b=2" alt="Shop logo" width="120"></td></tr>
  <tr>
    <td style="font-size:0"><h1 style="font-size:28px">Summer sale &mdash; up to 50&nbsp;% off</h1></td>
  </tr>
  <tr><td>
    <p>Dear Anna,<br>
       our <b>biggest</b> sale starts <a href="https://shop.example/sale?utm=x&amp;id=7">today at noon</a> and ends on Sunday.</p>
    <table class="btn"><tr><td bgcolor="#d00"><a href="https://shop.example/go?u=1&amp;t=abc" style="display:inline-block;padding:12px 24px;color:#ffffff"><strong>Shop now</strong></a></td></tr></table>
  </td></tr>
  <tr><td class="mobile">Open the app for free delivery</td><td class="desktop-only">Never shown to anybody</td></tr>
  <tr><td><code>SUMMER50</code></td></tr>
  <tr><td style="font-size:11px">You get this mail because you signed up. <a href="https://shop.example/unsubscribe">Unsubscribe</a> &copy; 2026</td></tr>
</table>
<img src="https://t.example/p.gif" width="1" height="1" style="display:block">
</body></html>`;

/** What Word makes: conditional comments, <o:p>, styles in comments, empty paragraphs. */
export const OUTLOOK = `<html xmlns:o="urn:schemas-microsoft-com:office:office"><head>
<!--[if gte mso 9]><xml><o:OfficeDocumentSettings><o:AllowPNG/></o:OfficeDocumentSettings></xml><![endif]-->
<style><!-- p.MsoNormal {margin:0cm; font-size:11.0pt} .MsoHide {display:none} --></style></head>
<body lang="EN-GB" link="#0563C1">
<div class="WordSection1">
<p class="MsoNormal"><span lang="EN-US">Dear team,<o:p></o:p></span></p>
<p class="MsoNormal"><o:p>&nbsp;</o:p></p>
<!--[if mso]><table><tr><td>Only in Outlook</td></tr></table><![endif]-->
<![if !mso]><p class="MsoNormal">The meeting<span style='mso-spacerun:yes'>  </span>moves to <b><span style="color:red">Friday</span></b>, room&nbsp;4 &lt;first floor&gt;.</p><![endif]>
<!--[if !mso]><!--><p class="MsoNormal">Please confirm.</p><!--<![endif]-->
<p class="MsoHide">Hidden by a class</p>
</div></body></html>`;

/** The mail that GMAIL_REPLY quotes. */
export const ORIGINAL = `<div dir="ltr"><div>Hello Maria,</div><div><br></div><div>the <b>new contract</b> is attached, please sign it <a href="https://sign.example/doc/42">on this page</a> before Friday.</div><div><br clear="all"></div><span class="gmail_signature_prefix">-- </span><br><div dir="ltr" class="gmail_signature"><div>Tom Becker<br>Head of Sales</div></div></div>`;

export const GMAIL_REPLY = `<div dir="ltr">Thanks Tom, I will sign it tomorrow.</div><br><div class="gmail_quote gmail_quote_container"><div dir="ltr" class="gmail_attr">On Mon, Dec 21, 2026 at 10:15&#8239;AM Tom Becker &lt;<a href="mailto:tom@sales.example">tom@sales.example</a>&gt; wrote:<br></div><blockquote class="gmail_quote" style="margin:0px 0px 0px 0.8ex;border-left:1px solid rgb(204,204,204);padding-left:1ex"><u></u>${ORIGINAL}</blockquote></div>`;

/** The same exchange as plain text, wrapped by the mail programs. */
export const TEXT_ORIGINAL = `Hello Maria,

the new contract is attached, please sign it on the page we talked about
last week before Friday. If anything is unclear, write to
legal@sales.example or call me.

Needed from you:
- the signed contract
- your tax number

-- 
Tom Becker
Head of Sales
`;

export const TEXT_REPLY = `Thanks Tom, I will sign it tomorrow.

On Mon, Dec 21, 2026 at 10:15 AM Tom Becker <tom@sales.example>
wrote:
${TEXT_ORIGINAL.trimEnd().split("\n").map((l) => (l ? `> ${l}` : ">")).join("\n")}
`;

export const TEXT_SECOND_REPLY = `Great, see you on Friday.

On Tue, Dec 22, 2026 at 9:01 AM Maria <maria@home.example> wrote:
${TEXT_REPLY.trimEnd().split("\n").map((l) => (l.startsWith(">") ? `>${l}` : l ? `> ${l}` : ">")).join("\n")}
`;

export const PERSIAN = `<div dir="rtl" style="font-family:Tahoma"><p>سلام آنا، قرار ما <b>فردا ساعت ۱۰</b> است.</p><p>لطفاً <a href="https://map.example/?q=1&amp;z=2">نشانی</a> را ببین!</p></div>`;

/** About [chars] characters of text in paragraphs that are all different. */
export function longHtml(chars: number): string {
	let out = "<div>";
	for (let i = 0, size = 0; size < chars; i++) {
		const p = `Paragraph number ${i} tells a rather long story about house ${i * 7} by the river, and the people who lived there for many years without ever leaving it.`;
		size += p.length;
		out += `<p>${p}</p>\n`;
	}
	return `${out}</div>`;
}
