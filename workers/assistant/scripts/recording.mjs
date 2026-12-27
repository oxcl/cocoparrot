// Fetches a recording of the lab (src/recordings.ts) with the signed-in wrangler: the newest, or the one whose id begins like the second argument.
// node scripts/recording.mjs <folder outside the repository> [id]     node scripts/recording.mjs list
import { execFileSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";

const sql = (command) => JSON.parse(execFileSync("npx", ["wrangler", "d1", "execute", "coco-assistant", "--remote", "--json", "--command", command], { maxBuffer: 1e9, stdio: ["ignore", "pipe", "ignore"] }))[0].results;
const all = sql("SELECT id, MIN(at) AS began, SUM(kind = 'mic') * 5 AS seconds, SUM(LENGTH(data)) AS bytes FROM recordings GROUP BY id ORDER BY began DESC");
const [folder, id = ""] = process.argv.slice(2);
if (!folder || folder === "list") {
	for (const r of all) console.log(r.id, new Date(r.began).toISOString(), `${r.seconds} s`, `${Math.round(r.bytes / 1e3)} KB`);
	process.exit();
}
const found = all.find((r) => r.id.startsWith(id));
if (!found) throw new Error("There is no such recording");
mkdirSync(folder, { recursive: true });
for (const [kind, rate] of [["mic", 16_000], ["voice", 24_000], ["notes"]]) {
	const parts = [];
	for (let rows, from = 0; (rows = sql(`SELECT hex(data) AS data FROM recordings WHERE id = '${found.id}' AND kind = '${kind}' AND part >= ${from} AND part < ${from + 8} ORDER BY part`)).length; from += 8) parts.push(...rows.map((r) => Buffer.from(r.data, "hex")));
	const data = Buffer.concat(parts);
	if (!rate) {
		writeFileSync(`${folder}/notes.jsonl`, data);
		continue;
	}
	const head = Buffer.alloc(44);
	head.write("RIFF", 0);
	head.writeUInt32LE(36 + data.length, 4);
	head.write("WAVEfmt ", 8);
	head.writeUInt32LE(16, 16);
	head.writeUInt16LE(1, 20);
	head.writeUInt16LE(1, 22);
	head.writeUInt32LE(rate, 24);
	head.writeUInt32LE(rate * 2, 28);
	head.writeUInt16LE(2, 32);
	head.writeUInt16LE(16, 34);
	head.write("data", 36);
	head.writeUInt32LE(data.length, 40);
	writeFileSync(`${folder}/${kind}.wav`, Buffer.concat([head, data]));
}
console.log(found.id, "→", folder);
