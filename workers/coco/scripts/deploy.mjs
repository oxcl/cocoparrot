// Deploys the owner's own server: wrangler.jsonc, which is everybody's, with what only theirs has (live.json). Everybody else's is
// installed by Coco Cloud. The database first: `npm run deploy` applies the migrations and then replaces the worker.
//   node scripts/deploy.mjs [--rehearsal]   rehearsal: at its own address only, with nothing that other servers still have
import { execFileSync } from "node:child_process";
import { readFileSync, rmSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const dir = fileURLToPath(new URL("..", import.meta.url));
const rehearsal = process.argv.includes("--rehearsal");
const text = readFileSync(`${dir}wrangler.jsonc`, "utf8").replace(/("(?:\\.|[^"\\])*")|\/\/[^\n]*/g, (_, string) => string ?? "").replace(/,(\s*[}\]])/g, "$1");
const config = JSON.parse(text);
const live = JSON.parse(readFileSync(`${dir}live.json`, "utf8"));

const hosts = rehearsal ? {} : live.hosts;
const file = "wrangler.live.json";
writeFileSync(
	dir + file,
	JSON.stringify({
		...config,
		workers_dev: false,
		routes: [live.address, ...Object.keys(hosts)].map((pattern) => ({ pattern, custom_domain: true })),
		vars: { ADDRESS: `https://${live.address}`, HOSTS: Object.entries(hosts).map(([host, app]) => `${app}=${host}`).join(","), VERSION: String(Math.floor(Date.now() / 60_000) - 29_000_000), INSTALLED_BY: "script" },
		d1_databases: [{ ...config.d1_databases[0], database_id: live.database_id }],
		...(!rehearsal && { r2_buckets: live.r2_buckets, queues: live.queues, send_email: live.send_email }),
		...(rehearsal && { triggers: { crons: [] } }),
	}),
);
try {
	const wrangler = (...args) => execFileSync("npx", ["wrangler", ...args, "-c", file], { cwd: dir, stdio: "inherit", env: { ...process.env, CI: "1" } });
	wrangler("d1", "migrations", "apply", "coco", "--remote");
	wrangler("deploy");
} finally {
	rmSync(dir + file);
}
