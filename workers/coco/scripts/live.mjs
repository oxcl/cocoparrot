// The server deployed by hand: wrangler.jsonc, which is everybody's, with what only this one has (live.json). Everybody else's is
// installed by Coco Cloud. docs/DEPLOY.md
//   npm run deploy              says the database's restore point, applies the new migrations, replaces the worker
//   npm run live -- <command>   any other command of Wrangler's for it: npm run live -- d1 time-travel info coco
import { spawnSync } from "node:child_process";
import { readFileSync, rmSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const dir = fileURLToPath(new URL("..", import.meta.url));
const text = readFileSync(`${dir}wrangler.jsonc`, "utf8").replace(/("(?:\\.|[^"\\])*")|\/\/[^\n]*/g, (_, string) => string ?? "").replace(/,(\s*[}\]])/g, "$1");
const config = JSON.parse(text);
const { address, hosts, database_id, ...bindings } = JSON.parse(readFileSync(`${dir}live.json`, "utf8"));

const file = `wrangler.live.${process.pid}.json`;
writeFileSync(
	dir + file,
	JSON.stringify({
		...config,
		...bindings,
		workers_dev: false,
		routes: [address, ...Object.keys(hosts)].map((pattern) => ({ pattern, custom_domain: true })),
		// The version counts minutes, like the apps' (android/release.sh).
		vars: { ADDRESS: `https://${address}`, HOSTS: Object.entries(hosts).map(([host, app]) => `${app}=${host}`).join(","), VERSION: String(Math.floor(Date.now() / 60_000) - 29_000_000), INSTALLED_BY: "script" },
		d1_databases: [{ ...config.d1_databases[0], database_id }],
	}),
);
const wrangler = (...args) => {
	const { status } = spawnSync("npx", ["wrangler", ...args, "-c", file], { cwd: dir, stdio: "inherit", env: { ...process.env, CI: "1" } });
	if (status !== 0) throw new Error(`wrangler ${args.slice(0, 3).join(" ")} failed`);
};
const asked = process.argv.slice(2);
try {
	if (asked.length) wrangler(...asked);
	else {
		wrangler("d1", "time-travel", "info", "coco");
		wrangler("d1", "migrations", "apply", "coco", "--remote");
		wrangler("deploy");
	}
} catch (e) {
	console.error(e.message);
	process.exitCode = 1;
} finally {
	rmSync(dir + file);
}
