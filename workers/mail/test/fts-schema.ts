// The mail_msg_fts part of the schema: msg_fts fed with text folded by @coco/items' sqlFold (the same rules as the query's
// normalize). search.test.ts checks the database against this, so the index and the shared folding can't drift.
import { sqlFold } from "@coco/items";

const COLS = ["subject", "from_addr", "to_addr", "snippet"] as const;

/** One indexed value: Proton's encrypted rows ("enc:", flagged by their subject) are left out, everything else folded. */
const value = (row: string, col: (typeof COLS)[number]) =>
	`CASE WHEN ${row}subject LIKE 'enc:%' THEN '' ELSE ${sqlFold(`COALESCE(${row}${col},'')`)} END`;
const values = (row: string) => COLS.map((col) => value(row, col)).join(",\n    ");
const insert = (row: string) => `INSERT INTO mail_msg_fts(rowid,${COLS.join(",")}) VALUES (${row}rowid,\n    ${values(row)})`;

export function ftsSchema(): string[] {
	return [
		`CREATE VIRTUAL TABLE mail_msg_fts USING fts5(${COLS.join(", ")}, tokenize='unicode61 remove_diacritics 2')`,
		`CREATE TRIGGER mail_msg_fts_ai AFTER INSERT ON mail_messages BEGIN\n  ${insert("new.")};\nEND`,
		"CREATE TRIGGER mail_msg_fts_ad AFTER DELETE ON mail_messages BEGIN\n  DELETE FROM mail_msg_fts WHERE rowid=old.rowid;\nEND",
		`CREATE TRIGGER mail_msg_fts_au AFTER UPDATE OF ${COLS.join(", ")} ON mail_messages BEGIN\n  DELETE FROM mail_msg_fts WHERE rowid=old.rowid;\n  ${insert("new.")};\nEND`,
	];
}
