// Coco's server: Coco Auth, Coco AI, Coco Push and every app, in one worker with one database (docs/ONE_SERVER.md). An app is
// at <address>/<app>, or at a domain of its own (HOSTS).
import { DurableObject } from "cloudflare:workers";
import { ChatGptLogin as AiLogin } from "@coco/ai-worker";
import { Hub, Outbox } from "@coco/mail-worker";
import { PushHub as PhonesHub } from "@coco/push-worker";
import paths from "../dist/files.json";
import { appsOn, tooOld } from "./apps";
import { startDue } from "./cron";
import { type App, type CocoEnv, envOf, filesOf, hostsOf, isApp, isPart, PARTS, type PartName, type Waiting } from "./env";
import { mounted } from "./mount";
import { panel } from "./panel";

export { LiveHub } from "@coco/live";
export { PushHub } from "@coco/push";

const files = new Map(Object.entries(paths).map(([app, list]) => [app, new Set(list)]));

/**
 * What is known about an address with a path is asked for in front of the path: /.well-known/oauth-authorization-server/jobs (RFC 8414).
 * The app answers it as its own.
 */
function wellKnown(request: Request): Request {
	const url = new URL(request.url);
	const [, what, part, rest = ""] = url.pathname.match(/^(\/\.well-known\/[\w-]+)\/([a-z]+)(\/.*)?$/) ?? [];
	if (!part || !isPart(part)) return request;
	url.pathname = `/${part}${what}${rest}`;
	return new Request(url, request);
}

/** The part a request is for, and the path it is under: none on a domain of its own. */
function partOf(request: Request, env: CocoEnv): { part: PartName; base: string } | null {
	const { host, pathname } = new URL(request.url);
	for (const [part, own] of hostsOf(env)) if (own === host) return { part, base: "" };
	const name = pathname.split("/", 2)[1];
	return isPart(name) ? { part: name, base: `/${name}` } : null;
}

async function answer(part: PartName, request: Request, env: CocoEnv, ctx: ExecutionContext, on: ReadonlySet<App>): Promise<Response> {
	const { pathname } = new URL(request.url);
	const own = files.get(part);
	if ((request.method === "GET" || request.method === "HEAD") && own && (own.has(pathname) || own.has(`${pathname.replace(/\/$/, "")}/index.html`))) {
		return filesOf(part, env.ASSETS).fetch(request);
	}
	return PARTS[part].fetch(request, envOf(part, env, ctx, (app) => on.has(app)), ctx);
}

const off = (app: string) => Response.json({ error: "app_off", message: `Coco ${app[0].toUpperCase()}${app.slice(1)} is turned off on this server. Turn it on in Coco Cloud.` }, { status: 404 });

export default {
	async fetch(asked, env, ctx) {
		const request = wellKnown(asked);
		if (tooOld(request.headers.get("Coco-App"))) {
			return Response.json({ error: "app_too_old", message: "This version of the app is too old for your server. Update the app." }, { status: 426 });
		}
		const to = partOf(request, env);
		if (!to) return panel.fetch(request, env, ctx);
		const on = await appsOn(env);
		if (isApp(to.part) && !on.has(to.part)) return off(to.part);
		// "/mail" itself: relative addresses in its scripts need the slash.
		const url = new URL(request.url);
		if (to.base && url.pathname === to.base) return Response.redirect(`${url.origin}${to.base}/${url.search}`, 308);
		return mounted(request, to.base, (inside) => answer(to.part, inside, env, ctx, on));
	},
	async scheduled({ scheduledTime }, env) {
		await startDue(env, scheduledTime, await appsOn(env));
	},
	/** What became of mail that was sent. */
	async queue(batch, env, ctx) {
		const on = await appsOn(env);
		await PARTS.mail.queue?.(batch, envOf("mail", env, ctx, (app) => on.has(app)), ctx);
	},
	/** Mail to a domain of the owner's. */
	async email(message, env, ctx) {
		const on = await appsOn(env);
		if (!on.has("mail")) return message.setReject("Not here");
		await PARTS.mail.email?.(message, envOf("mail", env, ctx, (app) => on.has(app)), ctx);
	},
} satisfies ExportedHandler<CocoEnv>;

/** Does one part's scheduled work, with limits of its own. */
export class Runner extends DurableObject<CocoEnv> {
	async run(part: PartName, cron: string, scheduledTime: number): Promise<void> {
		const work: Promise<unknown>[] = [];
		const ctx = { waitUntil: (p: Promise<unknown>) => void work.push(p), passThroughOnException() {}, props: {} } as unknown as ExecutionContext;
		const on = await appsOn(this.env);
		await PARTS[part].scheduled?.({ cron, scheduledTime, noRetry() {} } as ScheduledController, envOf(part, this.env, ctx, (app) => on.has(app)), ctx);
		// What it started may start more.
		for (let done = 0; done < work.length; done++) await work[done];
	}
}

/** A Durable Object of a part, which finds in its `env` what the part does. */
const kept = (part: PartName, env: CocoEnv, ctx: Waiting) => envOf(part, env, ctx, () => true);

export class PhoneHub extends PhonesHub {
	constructor(ctx: DurableObjectState, env: CocoEnv) {
		super(ctx, kept("push", env, ctx));
	}
}
export class MailHub extends Hub {
	constructor(ctx: DurableObjectState, env: CocoEnv) {
		super(ctx, kept("mail", env, ctx));
	}
}
export class MailOutbox extends Outbox {
	constructor(ctx: DurableObjectState, env: CocoEnv) {
		super(ctx, kept("mail", env, ctx));
	}
}
export class ChatGptLogin extends AiLogin {
	constructor(ctx: DurableObjectState, env: CocoEnv) {
		super(ctx, kept("ai", env, ctx));
	}
}

