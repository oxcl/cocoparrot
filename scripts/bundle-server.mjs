#!/usr/bin/env node
// Packs workers so that an app can set them up on someone's own Cloudflare account (android/core/cloud):
//
//   node scripts/bundle-server.mjs --out <dir> --version <number> auth birthday
//
// Each worker becomes <dir>/<worker>/manifest.json and the files it names, 0, 1, 2… (Android leaves some names out of
// an APK). The same sources give the same bytes: F-Droid builds the APK again and compares.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { extname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";

const root = fileURLToPath(new URL("..", import.meta.url));

/** Secrets the app makes up itself when it sets the worker up. */
const GENERATED_SECRETS = { auth: ["AUTH_SIGNING_KEYS", "PASSWORD_PEPPER"], push: ["SEALING_KEY"] };

// Buckets a worker does without: the app gives them only to those who want files, because R2 wants a card.
const OPTIONAL_BUCKETS = { jobs: ["FILES"] };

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

const { values: options, positionals: workers } = parseArgs({
	allowPositionals: true,
	options: { out: { type: "string" }, version: { type: "string", default: "0" } },
});
if (!options.out || !workers.length || !/^\d+$/.test(options.version)) {
	console.error("Usage: bundle-server.mjs --out <dir> [--version <number>] <worker>…");
	process.exit(2);
}

rmSync(options.out, { recursive: true, force: true });
for (const worker of workers) bundle(worker);

function bundle(worker) {
	const dir = join(root, "workers", worker);
	const config = readJsonc(join(dir, "wrangler.jsonc"));
	for (const key of ["queues", "send_email", "kv_namespaces", "vectorize"]) {
		if (config[key]) throw new Error(`${worker}: the app can't set up "${key}" yet (android/core/cloud).`);
	}
	const out = join(options.out, worker);
	mkdirSync(out, { recursive: true });

	let count = 0;
	const add = (bytes) => {
		const file = String(count++);
		writeFileSync(join(out, file), bytes);
		return file;
	};

	const built = mkdtempSync(join(tmpdir(), "coco-server-"));
	try {
		// Runs the worker's own build step too, so public/ is read after it.
		execFileSync("npx", ["wrangler", "deploy", "--dry-run", "--minify", "--outdir", built], {
			cwd: dir,
			stdio: ["ignore", "ignore", "inherit"],
			env: { ...process.env, WRANGLER_SEND_METRICS: "false", WRANGLER_HIDE_BANNER: "true" },
		});
		const modules = files(built)
			.filter((name) => name !== "README.md" && !name.endsWith(".map"))
			.map((name) => ({ name, type: moduleType(name), file: add(readFileSync(join(built, name))) }));

		const db = config.d1_databases?.[0];
		const manifest = {
			worker,
			name: config.name,
			main: "index.js",
			compatibilityDate: config.compatibility_date,
			compatibilityFlags: config.compatibility_flags ?? [],
			modules,
			vars: placeless(config),
			secrets: GENERATED_SECRETS[worker] ?? [],
			// A worker does without the others, except Coco Auth: the app leaves out what isn't there.
			services: (config.services ?? []).map((s) => ({ binding: s.binding, service: s.service, entrypoint: s.entrypoint, required: s.binding === "AUTH" })),
			durableObjects: (config.durable_objects?.bindings ?? []).map((d) => ({ binding: d.name, className: d.class_name })),
			durableObjectMigrations: (config.migrations ?? []).map((m) => ({ tag: m.tag, newClasses: m.new_sqlite_classes ?? [], deletedClasses: m.deleted_classes ?? [] })),
			buckets: (config.r2_buckets ?? []).map((b) => ({ binding: b.binding, name: b.bucket_name, optional: OPTIONAL_BUCKETS[worker]?.includes(b.binding) ?? false })),
			crons: config.triggers?.crons ?? [],
			database: db && {
				binding: db.binding,
				name: db.database_name,
				migrations: files(join(dir, "migrations"))
					.filter((name) => name.endsWith(".sql"))
					.map((name) => ({ name, file: add(readFileSync(join(dir, "migrations", name))) })),
			},
			ai: config.ai?.binding,
			// Without an address it is only called by the other workers.
			public: config.workers_dev !== false || Boolean(config.routes),
			assets: config.assets && assets(join(dir, config.assets.directory), config.assets, add),
		};
		const hash = createHash("sha256").update(JSON.stringify(manifest));
		for (let i = 0; i < count; i++) hash.update("\0").update(readFileSync(join(out, String(i))));
		writeFileSync(join(out, "manifest.json"), JSON.stringify({ version: Number(options.version), hash: hash.digest("hex").slice(0, 16), ...manifest }));
	} finally {
		rmSync(built, { recursive: true, force: true });
	}
}

function assets(dir, config, add) {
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

/** The vars with {auth} and {self} for the addresses of our own servers: the app fills in where it put them. */
function placeless(config) {
	const own = config.routes?.map((r) => `https://${r.pattern}`) ?? [];
	const auth = readJsonc(join(root, "workers/auth/wrangler.jsonc")).vars.ISSUER;
	return Object.fromEntries(
		Object.entries(config.vars ?? {}).map(([name, value]) => [name, own.reduce((v, url) => v.replaceAll(url, "{self}"), String(value).replaceAll(auth, "{auth}"))]),
	);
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
