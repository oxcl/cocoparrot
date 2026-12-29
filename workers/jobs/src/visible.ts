// What of the profile and the history there is for a caller: the one place that decides it. Agents read the whole
// profile, except who can be asked about the owner and the files. docs/jobs/API.md "No agent key, whatever its rights, can".
import { isOwner, type Caller } from "./caller";

/** SQL: there is an entry with the id `expr`. */
export const entryExists = (expr = "?"): string => `EXISTS (SELECT 1 FROM jobs_entries e WHERE e.id = ${expr} AND e.deleted_at IS NULL)`;

/** SQL: this row of `material`, `bullets` or `documents` is there: it goes with its entry, or it is general. */
export const partExists = (table: "jobs_material" | "jobs_bullets" | "jobs_documents"): string => `${table}.deleted_at IS NULL AND (${table}.entry_id IS NULL OR ${entryExists(`${table}.entry_id`)})`;

/** Fields of an entry's data that no agent sees or sets. */
export const OWNER_ONLY_DATA = ["reference"] as const;
/** Fields of an entry's data that agents read, but only the owner writes: they go out as they are. */
export const OWNER_WRITTEN_DATA = ["summary"] as const;

/** What agents find in the history. Everything else in it (the profile, agents, settings) is the owner's. */
const AGENT_HISTORY = ["job", "company", "note", "work", "run", "search", "searchLists"];

/** SQL: this row of `activity` exists for the caller. */
export const activityVisible = (caller: Caller): string => (isOwner(caller) ? "1" : `target_type IN (${AGENT_HISTORY.map((t) => `'${t}'`).join(", ")})`);
