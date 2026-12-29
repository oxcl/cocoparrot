// What the owner does with an item. Each is one batch: the item is closed and what follows from it is written, or
// nothing. The item remembers what it was closed with, so the same request again is answered the same.
import { commitChange, record } from "../activity";
import type { Owner } from "../caller";
import { again, must, mustChange } from "../db";
import type { ItemType } from "../items";
import { answerTarget, droppingAnswer, settling, type Answer } from "../jobs/answers";
import { MESSAGE_MAX, syncMessages, wording } from "../jobs/messages";
import { HttpError, now, type AppEnv } from "../lib";
import { bulletAbout, dropping, getBullet, rewriting } from "../profile/bullets";
import { answering } from "../profile/material";
import { FOLLOW_UP_MS } from "../jobs/status";
import { proofread } from "../profile/proofread";
import type { Fields } from "../target";
import { requiredText } from "../validation";
import { restartWork, startNextRound } from "../work/lifecycle";
import { answerDue, dueOf } from "./due";
import { ITEM_COLUMNS, readItems, type ItemRow } from "./read";

interface Doing {
	env: AppEnv;
	owner: Owner;
	item: ItemRow;
	body: Fields;
	at: number;
}

export interface Action {
	/** The items it can be done with. */
	for: readonly ItemType[];
	/** The fields of its body. */
	takes: readonly string[];
	run(doing: Doing): Promise<D1PreparedStatement[]>;
	/** The item stays open: there is more to do for it. */
	stays?: true;
	/** What the app is told besides that it is done. */
	gives?(env: AppEnv, itemId: string): Promise<Record<string, unknown>>;
}

/** Writes down what was done, for what leaves no other trace. */
async function noting({ env, owner, item, at }: Doing, action: string, says: string): Promise<D1PreparedStatement> {
	const [{ title }] = await readItems(env, owner, [item]);
	return record(env, owner, { action: `item.${action}`, targetType: "item", targetId: item.id, jobId: item.job_id, summary: `${says}: ${title}` }, at);
}

/** The text a Rewrite item is about. */
async function textOf({ env, owner, item }: Doing) {
	if (JSON.parse(item.data).kind === "bullet") return { bullet: await getBullet(env, item.ref_id!) };
	return { answer: (await env.DB.prepare(`SELECT id, question, text, author, draft FROM ${answerTarget.table} WHERE id = ?`).bind(item.ref_id).first<Answer>())! };
}

export const ACTIONS = {
	rewrite: {
		for: ["rewrite"],
		takes: ["text"],
		async run(doing) {
			const { env, owner, item, body, at } = doing;
			const { bullet, answer } = await textOf(doing);
			const around = async () => (bullet ? { about: await bulletAbout(env, owner, bullet), instead: bullet.text } : { about: answer!.question, instead: answer!.text });
			const words = typeof body.text === "string" ? await proofread(env, body.text, await around()) : (body.text ?? "");
			if (bullet) return rewriting(env, owner, bullet, words, item.job_id, at);
			return settling(env, owner, answer, words, item.job_id!, at);
		},
	},
	accept: {
		for: ["rewrite"],
		takes: [],
		async run(doing) {
			const { answer } = await textOf(doing);
			if (!answer) throw new HttpError(400, "A bullet can't be accepted as it is: only your own words go on a CV. Rewrite it or drop it");
			return settling(doing.env, doing.owner, answer, null, doing.item.job_id!, doing.at);
		},
	},
	drop: {
		for: ["rewrite"],
		takes: [],
		async run(doing) {
			const { env, owner, item, at } = doing;
			const { bullet, answer } = await textOf(doing);
			return bullet ? dropping(env, owner, bullet, item.job_id, at) : droppingAnswer(env, owner, answer, item.job_id!, at);
		},
	},
	/** The owner's words for a message, which is still to be sent then. */
	write: {
		for: ["message"],
		takes: ["text"],
		stays: true,
		async run({ env, owner, item, body, at }) {
			const words = await proofread(env, requiredText(body.text, "text", MESSAGE_MAX));
			return wording(env, owner, item, (await env.DB.prepare("SELECT name FROM jobs_contacts WHERE id = ?").bind(item.ref_id).first<string>("name"))!, words, at);
		},
	},
	answer: {
		for: ["answer"],
		takes: ["text"],
		async run({ env, owner, item, body, at }) {
			const { id, statements } = await answering(env, owner, JSON.parse(item.data), body, item.job_id, at);
			return [...statements, env.DB.prepare("UPDATE jobs_items SET ref_id = ? WHERE id = ?").bind(id, item.id), startNextRound(env, "?", [item.job_id], at)];
		},
		// Where it is kept now, which the owner may have changed when this is asked again.
		gives: async (env, id) => ({ entryId: await env.DB.prepare("SELECT jobs_material.entry_id FROM jobs_items JOIN jobs_material ON jobs_material.id = jobs_items.ref_id WHERE jobs_items.id = ?").bind(id).first<string | null>("entry_id") }),
	},
	dismiss: {
		for: ["answer", "message", "followup"],
		takes: [],
		async run(doing) {
			const { env, item, at } = doing;
			// It may have been answered before, and the answer taken back.
			const unanswered = env.DB.prepare("UPDATE jobs_items SET ref_id = NULL WHERE id = ? AND type = 'answer'").bind(item.id);
			return [await noting(doing, "dismiss", "Not needed"), ...(item.type === "answer" ? [unanswered, startNextRound(env, "?", [item.job_id], at)] : []), ...syncMessages(env, "?", [item.job_id], at)];
		},
	},
	done: {
		for: ["message", "followup", "prepare", "rejected", "confirmed", "interview", "quiet", "failed"],
		takes: [],
		// Having read an update changes nothing worth a line.
		run: async (doing) => (doing.item.section === "update" ? [] : [await noting(doing, "done", "Done"), ...syncMessages(doing.env, "?", [doing.item.job_id], doing.at)]),
	},
	later: {
		for: ["followup"],
		takes: [],
		async run(doing) {
			const { env, item, at } = doing;
			return [
				env.DB.prepare("UPDATE jobs_jobs SET follow_up_at = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL").bind(at + FOLLOW_UP_MS, at, item.job_id),
				mustChange(env),
				await noting(doing, "later", "In a week again"),
			];
		},
	},
	retry: {
		for: ["failed"],
		takes: [],
		async run(doing) {
			const { env, item, at } = doing;
			return [must(env, "(SELECT status FROM jobs_work WHERE id = ?) = 'failed'", item.ref_id), ...restartWork(env, "id = ?", [item.ref_id], at), await noting(doing, "retry", "Started again")];
		},
	},
} as const satisfies Record<string, Action>;

/** What can be done with an item: the actions above, and the answers to what is due (due.ts). */
export type ActionName = keyof typeof ACTIONS | "decline";
export const ACTION_NAMES = [...Object.keys(ACTIONS), "decline"] as ActionName[];
export const takesOf = (name: ActionName): readonly string[] => (name === "decline" ? [] : ACTIONS[name].takes);

export async function act(env: AppEnv, owner: Owner, id: string, name: ActionName, body: Fields): Promise<Record<string, unknown>> {
	const due = dueOf(id);
	if (due) {
		await answerDue(env, owner, due, name);
		return {};
	}
	if (name === "decline") throw new HttpError(400, "Only an offer can be declined");
	const action: Action = ACTIONS[name];
	const doneWith = JSON.stringify({ action: name, ...body });
	await again(async () => {
		const item = await env.DB.prepare(`SELECT ${ITEM_COLUMNS} FROM jobs_items WHERE id = ?`).bind(id).first<ItemRow>();
		if (!item) throw new HttpError(404, "No such item");
		if (!action.for.includes(item.type)) throw new HttpError(400, `This isn't something to ${name}: the item is of the type ${item.type}`);
		if (item.state !== "open") {
			if (item.done_with === doneWith) return;
			throw new HttpError(409, item.state === "done" ? "This is done already" : "This isn't needed any more");
		}
		const at = now();
		await commitChange(env, owner, [
			...(action.stays
				? [must(env, "(SELECT state FROM jobs_items WHERE id = ?) = 'open'", id)]
				: [env.DB.prepare("UPDATE jobs_items SET state = 'done', closed_at = ?, done_with = ? WHERE id = ? AND state = 'open'").bind(at, doneWith, id), mustChange(env)]),
			...(await action.run({ env, owner, item, body, at })),
		]);
	});
	return (await action.gives?.(env, id)) ?? {};
}
