import { env } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { NOT_TEXT, receive } from "../src/domain";

describe("the text of an HTML-only mail", () => {
	it("leaves out scripts, styles, the title and comments", () => {
		const html = "<TITLE>t</TITLE><style>a{}</style><!-- <b>c</b> --><SCRIPT>document.body.innerHTML='x'</SCRIPT ><p>Hello <b>you</b></p>";
		expect(html.replace(NOT_TEXT, " ").replace(/\s+/g, " ").trim()).toBe("Hello you");
	});
});

describe("the addresses a domain accepts", () => {
	const raw = "From: Robin <robin@example.org>\r\nTo: you\r\nSubject: Hello\r\n\r\nHi";
	/** Why the mail was refused, or null when it is in the inbox. */
	async function mail(to: string): Promise<string | null> {
		let refused: string | null = null;
		const msg = { from: "robin@example.org", to, raw: new Response(raw).body, rawSize: raw.length, setReject: (why: string) => { refused = why; } };
		await receive(msg as unknown as ForwardableEmailMessage, env as never);
		const { n } = (await env.DB.prepare("SELECT COUNT(*) AS n FROM mail_messages WHERE to_addr=? AND labels LIKE '%INBOX%'").bind(to.toLowerCase()).first<{ n: number }>())!;
		expect(n > 0).toBe(refused === null);
		return refused;
	}

	beforeAll(async () => {
		await env.DB.batch([
			env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,catch_all,open_prefix) VALUES (901,'open.test','-','domain','important',0,'jh-')"),
			env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,catch_all) VALUES (902,'closed.test','-','domain','important',0)"),
			env.DB.prepare("INSERT INTO mail_accounts (id,email,refresh_token_enc,provider,tier,catch_all) VALUES (903,'all.test','-','domain','disposable',1)"),
			env.DB.prepare("INSERT INTO mail_aliases (account_id,address) VALUES (901,'contactme@open.test')"),
			env.DB.prepare("INSERT INTO mail_aliases (account_id,address,enabled) VALUES (901,'jh-off@open.test',0)"),
		]);
	});

	it("takes existing aliases and made-up ones with the prefix", async () => {
		for (const local of ["contactme", "jh-desk", "JH-Hello", "jh-front-desk-2", `jh-${"a".repeat(37)}`]) expect(await mail(`${local}@open.test`), local).toBeNull();
		const al = await env.DB.prepare("SELECT enabled,tier,count FROM mail_aliases WHERE address='jh-desk@open.test'").first();
		expect(al).toEqual({ enabled: 1, tier: null, count: 1 }); // no tier of its own: as important as the domain
	});

	it("refuses everything else and remembers none of it", async () => {
		for (const local of ["info", "jh", "jh-", "jh--a", "jh-a-", "jh-a.b", "jh-a+b", "xjh-a", `jh-${"a".repeat(38)}`]) expect(await mail(`${local}@open.test`), local).toBe("550 no such address");
		expect(await mail("jh-desk@closed.test")).toBe("550 no such address");
		expect(await env.DB.prepare("SELECT COUNT(*) AS n FROM mail_aliases WHERE address IN ('info@open.test','jh-a.b@open.test','jh-desk@closed.test')").first()).toEqual({ n: 0 });
	});

	it("refuses an address that was turned off, and takes any on a catch-all domain", async () => {
		expect(await mail("jh-off@open.test")).toBe("550 address disabled");
		expect(await mail("anything.at+all@all.test")).toBeNull();
	});
});
