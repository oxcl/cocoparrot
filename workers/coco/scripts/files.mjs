// Puts the apps' public files together for the one server: dist/files/<app>/…, their _headers in one, and dist/files.json with
// every path that is there, so that the worker only asks for files that exist.
import { execFileSync } from "node:child_process";
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const workers = fileURLToPath(new URL("../..", import.meta.url));
const dist = `${workers}coco/dist`;
const APPS = ["cloud", "auth", "mail", "messenger", "jobs", "calendar", "birthday", "pills", "dialer"];

execFileSync("npm", ["run", "--silent", "build:client"], { cwd: `${workers}calendar`, stdio: "inherit" });
rmSync(dist, { recursive: true, force: true });
mkdirSync(`${dist}/files`, { recursive: true });

const paths = {};
const headers = [];
for (const app of APPS) {
	const from = `${workers}${app === "cloud" ? "coco" : app}/public`;
	if (!existsSync(from)) continue;
	cpSync(from, `${dist}/files/${app}`, { recursive: true, filter: (path) => !path.endsWith("/_headers") });
	paths[app] = readdirSync(from, { recursive: true, withFileTypes: true })
		.filter((e) => e.isFile() && e.name !== "_headers")
		.map((e) => `${e.parentPath}/${e.name}`.slice(from.length))
		.sort();
	if (existsSync(`${from}/_headers`)) headers.push(readFileSync(`${from}/_headers`, "utf8").replace(/^\//gm, `/${app}/`));
}
writeFileSync(`${dist}/files/_headers`, headers.join("\n"));
writeFileSync(`${dist}/files.json`, JSON.stringify(paths));
