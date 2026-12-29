#!/usr/bin/env node
// Packs Coco's server (workers/coco) into one file, which Coco Cloud downloads and installs on someone's own Cloudflare account
// (android/apps/cloud, server/ServerBundle.kt):
//
//   node scripts/bundle-server.mjs --out <file> --version <number>
//
// The file, gzipped: the length of the manifest (4 bytes, the highest first), the manifest as JSON, then the files it names by
// their place in `files`, one after the other. android/release.sh puts a signature before it.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { extname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { gzipSync } from "node:zlib";

const dir = fileURLToPath(new URL("../workers/coco", import.meta.url));

/** Secrets that Coco Cloud makes up when it installs the server, and adds when a later version brings one. */
const SECRETS = ["AUTH_SIGNING_KEYS", "PASSWORD_PEPPER", "SEALING_KEY", "SETTINGS_KEY", "TOKEN_ENC_KEY", "SESSION_SECRET"];

/** What the server does without until the person wants files, because R2 asks for a card. */
const BUCKETS = [
	{ binding: "JOBS_FILES", name: "coco-jobs" },
	{ binding: "MAIL_IMAGES", name: "coco-mail-images" },
];

const CONTENT_TYPES = {
	".html": "text/html; charset=utf-8",
	".css": "text/css; charset=utf-8",
	".js": "text/javascript; charset=utf-8",
	".json": "application/json",
	".webmanifest": "application/manifest+json",
	".svg": "image/svg+xml",
	".png": "image/png",
	".webp": "image/webp",
	".ico": "image/x-icon",
	".woff2": "font/woff2",
	".txt": "text/plain; charset=utf-8",
};

const { values: options } = parseArgs({ options: { out: { type: "string" }, version: { type: "string" } } });
if (!options.out || !/^\d+$/.test(options.version ?? "")) {
	console.error("Usage: bundle-server.mjs --out <file> --version <number>");
	process.exit(2);
}

const contents = [];
/** Puts [bytes] in the file; its place there. */
const add = (bytes) => contents.push(bytes) - 1;

const built = mkdtempSync(join(tmpdir(), "coco-server-"));
try {
	// Runs the worker's own build step too, so its files are read after it.
	execFileSync("npx", ["wrangler", "deploy", "--dry-run", "--minify", "--outdir", built], {
		cwd: dir,
		stdio: ["ignore", "ignore", "inherit"],
		env: { ...process.env, WRANGLER_SEND_METRICS: "false", WRANGLER_HIDE_BANNER: "true" },
	});
	const config = readJsonc(join(dir, "wrangler.jsonc"));
	const known = ["$schema", "name", "keep_vars", "main", "compatibility_date", "compatibility_flags", "observability", "rules", "build", "assets", "triggers", "d1_databases", "ai", "durable_objects", "migrations"];
	const other = Object.keys(config).find((key) => !known.includes(key));
	if (other) throw new Error(`Coco Cloud can't set up "${other}" yet (android/apps/cloud, ServerSetup.kt).`);
	const db = config.d1_databases[0];
	const manifest = {
		version: Number(options.version),
		name: config.name,
		main: "index.js",
		compatibilityDate: config.compatibility_date,
		compatibilityFlags: config.compatibility_flags,
		observability: config.observability,
		modules: files(built)
			.filter((name) => name !== "README.md" && !name.endsWith(".map"))
			.map((name) => ({ name, type: moduleType(name), file: add(readFileSync(join(built, name))) })),
		secrets: SECRETS,
		buckets: BUCKETS,
		durableObjects: config.durable_objects.bindings.map((d) => ({ binding: d.name, className: d.class_name })),
		durableObjectMigrations: config.migrations.map((m) => ({ tag: m.tag, newClasses: m.new_sqlite_classes ?? [], deletedClasses: m.deleted_classes ?? [] })),
		crons: config.triggers.crons,
		database: {
			binding: db.binding,
			name: db.database_name,
			migrations: files(join(dir, "migrations"))
				.filter((name) => name.endsWith(".sql"))
				.map((name) => ({ name, file: add(readFileSync(join(dir, "migrations", name))) })),
		},
		ai: config.ai.binding,
		assets: assets(join(dir, config.assets.directory), config.assets),
	};
	const json = Buffer.from(JSON.stringify({ ...manifest, files: contents.map((bytes) => bytes.length) }));
	const length = Buffer.alloc(4);
	length.writeUInt32BE(json.length);
	const file = gzipSync(Buffer.concat([length, json, ...contents]), { level: 9 });
	writeFileSync(options.out, file);
	console.log(`${options.out}: version ${options.version}, ${contents.length} files, ${(file.length / 1e6).toFixed(1)} MB`);
} finally {
	rmSync(built, { recursive: true, force: true });
}

function assets(dir, config) {
	const special = { _headers: undefined, _redirects: undefined };
	const listed = [];
	for (const name of files(dir)) {
		const bytes = readFileSync(join(dir, name));
		if (name in special) special[name] = bytes.toString("utf8");
		else if (!name.startsWith(".")) {
			const type = CONTENT_TYPES[extname(name)];
			if (!type) throw new Error(`No content type for ${name}: add it to bundle-server.mjs.`);
			const hash = createHash("sha256").update(bytes).update(extname(name)).digest("hex").slice(0, 32);
			listed.push({ path: `/${name}`, hash, size: bytes.length, type, file: add(bytes) });
		}
	}
	return {
		binding: config.binding,
		config: {
			html_handling: config.html_handling,
			not_found_handling: config.not_found_handling,
			run_worker_first: config.run_worker_first,
			_headers: special._headers,
			_redirects: special._redirects,
		},
		files: listed,
	};
}

function moduleType(name) {
	const type = { ".js": "application/javascript+module", ".mjs": "application/javascript+module", ".wasm": "application/wasm", ".ttf": "application/octet-stream" }[extname(name)];
	if (!type) throw new Error(`No module type for ${name}: add it to bundle-server.mjs.`);
	return type;
}

/** Every file below [dir], relative to it with "/", in an order that is the same on every machine. */
function files(dir) {
	return readdirSync(dir, { recursive: true })
		.filter((name) => statSync(join(dir, name)).isFile())
		.map((name) => relative(".", name).split("\\").join("/"))
		.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
}

/** JSON with comments and commas at the end, as Wrangler takes it. */
function readJsonc(path) {
	const text = readFileSync(path, "utf8");
	const plain = text
		.replace(/("(?:[^"\\]|\\.)*")|\/\/[^\n]*|\/\*[\s\S]*?\*\//g, (_, string) => string ?? "")
		.replace(/("(?:[^"\\]|\\.)*")|,(?=\s*[}\]])/g, (_, string) => string ?? "");
	return JSON.parse(plain);
}
