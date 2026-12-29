import type { AiServiceMethods } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";
import ai, { AiService, type Methods, type Part } from "@coco/ai-worker";
import auth, { AuthService } from "@coco/auth-worker";
import birthday, { BirthdayService } from "@coco/birthday-worker";
import calendar, { CalendarService } from "@coco/calendar-worker";
import dialer from "@coco/dialer-worker";
import jobs from "@coco/jobs-worker";
import mail, { MailAccounts } from "@coco/mail-worker";
import messenger from "@coco/messenger-worker";
import pills, { PillsService } from "@coco/pills-worker";
import push from "@coco/push-worker";
import { type AiSettings, type Known, lastKnown } from "./apps";

/** What is always there, and the apps, which are turned on and off (apps.ts). */
export const PARTS = { auth, ai, push, mail, messenger, jobs, calendar, birthday, pills, dialer } satisfies Record<string, Part>;
export type PartName = keyof typeof PARTS;
export const APPS = ["mail", "messenger", "jobs", "calendar", "birthday", "pills", "dialer"] as const satisfies readonly PartName[];
export type App = (typeof APPS)[number];
export const isApp = (name: string): name is App => (APPS as readonly string[]).includes(name);
/** Coco Cloud, the server's own pages (web/), is reached like an app. */
export type Place = PartName | "cloud";
export const isPlace = (name: string): name is Place => name === "cloud" || isPart(name);
export const isPart = (name: string): name is PartName => Object.hasOwn(PARTS, name);

export interface CocoEnv {
	DB: D1Database;
	ASSETS: Fetcher;
	RUNNER: DurableObjectNamespace<import("./index").Runner>;
	PUSH_HUB: DurableObjectNamespace;
	PHONE_HUB: DurableObjectNamespace;
	LIVE_HUB: DurableObjectNamespace;
	MAIL_HUB: DurableObjectNamespace;
	MAIL_OUTBOX: DurableObjectNamespace;
	CHATGPT: DurableObjectNamespace;
	/** Files, for those who want them: R2 asks for a card. */
	JOBS_FILES?: R2Bucket;
	MAIL_IMAGES?: R2Bucket;
	/** Encrypts what is set in Coco Cloud. */
	SETTINGS_KEY: string;
	/** Where this server is reached, without a slash at the end. */
	ADDRESS: string;
	/** Apps with a domain of their own: "mail=mail.example.com,auth=auth.example.com". */
	HOSTS?: string;
	/** Set by who installed it: the version of the server, and how it got here ("app", "script"). */
	VERSION?: string;
	INSTALLED_BY?: string;
}

/** The domains of their own that apps have, and whose each is. An app may have several: the first is its address. */
export function hostsOf(env: Pick<CocoEnv, "HOSTS">): Map<string, Place> {
	const pairs = (env.HOSTS ?? "").split(",").map((pair) => pair.trim().toLowerCase().split("="));
	return new Map(pairs.flatMap(([part, host]) => (part && host && isPlace(part) ? [[host, part] as const] : [])));
}

/** Where a part is reached from outside. */
export const addressOf = (env: CocoEnv, part: Place): string => {
	const [host] = [...hostsOf(env)].find(([, whose]) => whose === part) ?? [];
	return host ? `https://${host}` : `${env.ADDRESS}/${part}`;
};

export const authOf = (env: CocoEnv, ctx: Waiting) => new AuthService(ctx as ExecutionContext, envOf("auth", env, ctx, lastKnown())) as unknown as AuthBinding;

/** For Coco Cloud's own pages: like an app's, with sign-in and nothing else of the parts. */
export const cloudEnv = (env: CocoEnv, ctx: Waiting) => ({
	...env,
	get AUTH() {
		return authOf(env, ctx);
	},
});

/** Coco AI as it is with these settings, saved or not. */
export const aiOf = (env: CocoEnv, ctx: Waiting, ai: AiSettings) => new AiService(ctx as ExecutionContext, envOf("ai", env, ctx, { on: new Set(), ai })) as unknown as AiServiceMethods;

export type Waiting = Pick<ExecutionContext, "waitUntil">;

/** Secrets and settings that are one part's alone. */
const PRIVATE: readonly [PartName, RegExp][] = [
	["auth", /^(AUTH_SIGNING_KEYS|PASSWORD_PEPPER|SETUP_TOKEN)$/],
	["ai", /^((AI|VOICE|DECIDE|SEARCH|LIVE)_(URL|MODEL|KEY)|CHATGPT_LOGIN|OPENCODE_API_KEY|DEV_LLM_URL)$/],
	["push", /^SEALING_KEY$/],
	["mail", /^(TOKEN_ENC_KEY|SESSION_SECRET|GOOGLE_CLIENT_\w+|MS_CLIENT_\w+|PUBSUB_\w+|EMAIL|STORAGE_WARN_BYTES)$/],
];
const isOthers = (name: string, part: PartName) => PRIVATE.some(([owner, names]) => owner !== part && names.test(name));

/** Object ids of one app are never another's, though all use the same class. */
const own = (part: PartName, all: DurableObjectNamespace) => ({
	idFromName: (name: string) => all.idFromName(`${part}:${name}`),
	getByName: (name: string) => all.getByName(`${part}:${name}`),
	get: (id: DurableObjectId) => all.get(id),
});

/**
 * What one part finds in its `env`: the bindings it had as a worker of its own, but only its own. Other parts are called as they
 * were over a service binding, by the methods they offer and nothing else, and not at all while they are off. The settings of
 * Coco AI from Coco Cloud count before the ones the server was installed with.
 */
export function envOf(part: PartName, env: CocoEnv, ctx: Waiting, known: Known): object {
	const { RUNNER, PUSH_HUB, PHONE_HUB, LIVE_HUB, MAIL_HUB, MAIL_OUTBOX, CHATGPT, JOBS_FILES, MAIL_IMAGES, ASSETS, SETTINGS_KEY, ...rest } = env;
	const { ADDRESS, HOSTS, VERSION, INSTALLED_BY, ...bound } = rest;
	const shared = Object.fromEntries(Object.entries(bound).filter(([name]) => !isOthers(name, part)));
	const service = (Class: Methods, of: PartName) => new Class(ctx as ExecutionContext, envOf(of, env, ctx, known));
	const app = (Class: Methods, of: App) => (known.on.has(of) ? service(Class, of) : undefined);
	const common = {
		...shared,
		APP_ENV: "production",
		AUTH_CONSOLE_URL: addressOf(env, "auth"),
		BASE_URL: addressOf(env, part),
		// Made when they are asked for: two parts may call each other.
		get AUTH() {
			return service(AuthService, "auth");
		},
		get AI() {
			return service(AiService, "ai");
		},
	};
	const add = <T extends object>(more: T) => Object.defineProperties(common, Object.getOwnPropertyDescriptors(more));
	switch (part) {
		case "auth":
			return { ...shared, ISSUER: addressOf(env, "auth"), REQUIRE_OWNER_MFA: "false", APPS: [...APPS, "assistant", "cloud"].join(",") };
		case "ai":
			return { ...shared, ...known.ai, CHATGPT };
		case "push":
			return add({ PUSH_HUB: PHONE_HUB });
		case "mail":
			return add({
				ASSETS: filesOf("mail", ASSETS),
				HUB: MAIL_HUB,
				OUTBOX: MAIL_OUTBOX,
				PUSH_HUB: own(part, PUSH_HUB),
				IMAGES: MAIL_IMAGES,
				PUBSUB_AUDIENCE: `${addressOf(env, "mail")}/pubsub`,
				get CALENDAR() {
					return app(CalendarService, "calendar");
				},
			});
		case "calendar":
			return add({
				PUSH_HUB: own(part, PUSH_HUB),
				get MAIL() {
					return app(MailAccounts, "mail");
				},
				get BIRTHDAY() {
					return app(BirthdayService, "birthday");
				},
				get PILLS() {
					return app(PillsService, "pills");
				},
			});
		case "birthday":
		case "pills":
			return add({
				PUSH_HUB: own(part, PUSH_HUB),
				get CALENDAR() {
					return app(CalendarService, "calendar");
				},
			});
		case "messenger":
			return add({ PUSH_HUB: own(part, PUSH_HUB), LIVE_HUB: own(part, LIVE_HUB) });
		case "jobs":
			return add({ PUSH_HUB: own(part, PUSH_HUB), FILES: JOBS_FILES });
		case "dialer":
			return common;
	}
}

/** The files of one app, asked for by its own paths. */
export const filesOf = (part: Place, files: Fetcher) => ({
	async fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
		const request = new Request(input as RequestInfo, init);
		const url = new URL(request.url);
		const res = await files.fetch(new Request(`${url.origin}/${part}${url.pathname}${url.search}`, request));
		const to = res.headers.get("Location");
		if (!to?.startsWith(`/${part}/`)) return res;
		const headers = new Headers(res.headers);
		headers.set("Location", to.slice(part.length + 1));
		return new Response(res.body, { status: res.status, headers });
	},
});
