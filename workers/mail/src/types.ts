import type { AiBinding } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";
import type { CalendarServiceMethods } from "@coco/calendar-sdk";
import type { PushHubEnv } from "@coco/push";

export interface Env extends MsEnv, PushHubEnv {
  DB: D1Database;
  /** Coco Auth over RPC (users, sessions, API keys). */
  AUTH: AuthBinding;
  /** Coco AI over RPC (translation). */
  AI: AiBinding;
  /** Coco Calendar over RPC (is an invitation in a calendar, put it there, answer it). */
  CALENDAR: CalendarServiceMethods;
  /** The Coco Auth console (password, two-step verification, sessions). */
  AUTH_CONSOLE_URL?: string;
  ASSETS: Fetcher;
  HUB: DurableObjectNamespace;
  /** Wakes when the next mail is due (drafts.ts). */
  OUTBOX: DurableObjectNamespace;
  IMAGES: R2Bucket;
  /** Cloudflare Email Service send binding (domain accounts). */
  EMAIL?: { send(m: unknown): Promise<{ messageId?: string }> };
  /** Warn when stored mail + images pass this many bytes (default 3 GiB). */
  STORAGE_WARN_BYTES?: string;
  BASE_URL: string;
  GOOGLE_CLIENT_ID: string;
  GOOGLE_CLIENT_SECRET: string;
  TOKEN_ENC_KEY: string;
  /** Signs OAuth state, connect tickets and /img links (not logins: those are Coco Auth's). */
  SESSION_SECRET: string;
  /** Unset: no Gmail push, Gmail accounts are polled. */
  PUBSUB_TOPIC?: string;
  PUBSUB_AUDIENCE: string;
  PUBSUB_SA_EMAIL: string;
}

export interface MsEnv { MS_CLIENT_ID?: string; MS_CLIENT_SECRET?: string }

/** A provider-native folder / label / category, exposed so clients can browse the account the way its own web UI does. */
export interface NativeFolder {
  id: string;                                   // opaque; pass back to /api/accounts/:id/folders/:id/messages
  name: string;                                 // display name (full path for nested folders)
  kind: "system" | "category" | "label" | "folder";
  parentId?: string | null;
  label?: string;                               // set when this folder is one of Cocomail's normalised labels (INBOX, SENT, DRAFT, SPAM, TRASH, STARRED, ARCHIVE): the fast local list can be used
  unread?: number; total?: number;
}
export interface FolderPage { ids: string[]; next: string | null }
