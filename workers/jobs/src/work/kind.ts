import type { Agent } from "../caller";
import type { Fields } from "../target";
import type { AppEnv } from "../lib";
import type { WorkRow } from "./lifecycle";

/** A completed piece of work: what it answers (now and when it is sent again), and what writes it. */
export interface Outcome {
	result: Record<string, unknown>;
	statements: D1PreparedStatement[];
	/** Once it is written: whom to tell. */
	after?(): Promise<void>;
}

/** A kind of work. The endpoints and the agents' guide are both made from this, so they can't say different things. */
export interface Kind {
	/** What the work is, for the guide. */
	about: string;
	/** What a claim answers next to `work`, `claim` and `expiresAt`. */
	gives: string;
	/** The fields of the result: no others are taken. Each with what it has to be. */
	fields: Record<string, string>;
	/** A result that would be taken. */
	example: Record<string, unknown>;
	/** How to do it well, and what is enforced. */
	rules: readonly string[];
	/** Everything needed to do it, as this agent may see it. */
	payload(env: AppEnv, agent: Agent, work: WorkRow): Promise<Record<string, unknown>>;
	/** Checks a result (a 400 says what to fix) and plans what it changes. The claim is checked, and the work marked done, around it. */
	complete(env: AppEnv, agent: Agent, work: WorkRow, body: Fields, runId: string | null, at: number): Promise<Outcome>;
}
