// What migration 0021 must contain: msg_fts fed with text folded by @coco/items' sqlFold (the same rules as the query's
// normalize). search.test.ts checks the migration file against this, so the index and the shared folding can't drift.
import { sqlFold } from "@coco/items";

const COLS = ["subject", "from_addr", "to_addr", "snippet"] as const;

/** One indexed value: Proton's encrypted rows ("enc:", flagged by their subject) are left out, everything else folded. */
const value = (row: string, col: (typeof COLS)[number]) =>
	`CASE WHEN ${row}subject LIKE 'enc:%' THEN '' ELSE ${sqlFold(`COALESCE(${row}${col},'')`)} END`;
const values = (row: string) => COLS.map((col) => value(row, col)).join(",\n    ");
const insert = (row: string) => `INSERT INTO msg_fts(rowid,${COLS.join(",")}) VALUES (${row}rowid,\n    ${values(row)})`;

export function ftsMigration(): string[] {
	return [
		"DROP TRIGGER msg_fts_ai",
		"DROP TRIGGER msg_fts_ad",
		"DROP TRIGGER msg_fts_au",
		"DROP TABLE msg_fts",
		`CREATE VIRTUAL TABLE msg_fts USING fts5(${COLS.join(", ")}, tokenize='unicode61 remove_diacritics 2')`,
		`INSERT INTO msg_fts(rowid,${COLS.join(",")})\n  SELECT rowid,\n    ${values("")}\n  FROM messages`,
		`CREATE TRIGGER msg_fts_ai AFTER INSERT ON messages BEGIN\n  ${insert("new.")};\nEND`,
		"CREATE TRIGGER msg_fts_ad AFTER DELETE ON messages BEGIN\n  DELETE FROM msg_fts WHERE rowid=old.rowid;\nEND",
		`CREATE TRIGGER msg_fts_au AFTER UPDATE OF ${COLS.join(", ")} ON messages BEGIN\n  DELETE FROM msg_fts WHERE rowid=old.rowid;\n  ${insert("new.")};\nEND`,
	];
}
