// Each app's worker, as the one server uses it (tsconfig.json, "paths"). They are checked with their own bindings in their own folders;
// here they only are what this says, the same for all.
import type { DurableObject } from "cloudflare:workers";

export interface Part {
	fetch(request: Request, env: object, ctx: ExecutionContext): Response | Promise<Response>;
	scheduled?(controller: ScheduledController, env: object, ctx: ExecutionContext): void | Promise<void>;
	queue?(batch: MessageBatch, env: object, ctx: ExecutionContext): Promise<void>;
	email?(message: ForwardableEmailMessage, env: object, ctx: ExecutionContext): Promise<void>;
}
declare const part: Part;
export default part;

/** An RPC class: here it is made and called like any other. */
export type Methods = new (ctx: ExecutionContext, env: object) => object;
export declare const AiService: Methods;
export declare const AuthService: Methods;
export declare const BirthdayService: Methods;
export declare const CalendarService: Methods;
export declare const MailAccounts: Methods;
export declare const PillsService: Methods;

/** What opens a call to the live model (workers/ai, live.ts), or an error of Coco AI. */
export declare const liveLogin: (env: object, refused?: string) => Promise<{ access: string; account: string; until: number | null } | { error: string; status: number; message?: string }>;

type Keeper = new (ctx: DurableObjectState, env: object) => DurableObject;
export declare const ChatGptLogin: Keeper;
export declare const Hub: Keeper;
export declare const Outbox: Keeper;
export declare const PushHub: Keeper;
