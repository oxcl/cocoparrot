import { isSupported, type PushTransport } from "@coco/push";
import { Card, CardPage, Field, Item, Pill, Time, Toast } from "@coco/web-ui";
import { Hono, type Context } from "hono";
import type { Child } from "hono/jsx";
import { createKey, createUser, listDevices, listKeys, listUsers, removeDevice, revokeKey, updateLine, updateUser } from "../admin";
import { isOwner } from "../auth";
import { listLines, views, type Line } from "../core";
import type { AppEnv } from "../lib";
import { AppPage, requireLogin, type WebEnv } from "./layout";

/** Lines, phones, API keys, users and their permissions. */
export const settings = new Hono<WebEnv>();

const PERM_NAMES = ["read", "send", "organize"] as const;

/** What `/settings?done=…` says about the change that led there. */
const DONE: Record<string, string> = {
	line: "Name saved",
	device: "Phone unpaired",
	key: "Key revoked",
	user: "User created. Tick their permissions below.",
	password: "Password changed",
	permissions: "Permissions saved",
	enabled: "User enabled",
	disabled: "User disabled",
};
/** How a phone gets its pushes, and whether they can't arrive because this server lost that way. */
function pushFact(env: AppEnv, push: PushTransport): string {
	const name = { fcm: "Google push", unified: "Through Coco Hub", socket: "Always connected", none: "Checks now and then" }[push];
	return isSupported(env, push) ? name : `${name} (this server can't send it)`;
}

const done = (c: Context<WebEnv>, what: string) => c.redirect(`/settings?done=${what}`);

const SettingsPage = async ({ c, title, children }: { c: Context<WebEnv>; title: string; children: Child }) => (
	<AppPage c={c} title={title} groups={(await views(c.env, c.var.p)).groups} active="settings">
		<CardPage>{children}</CardPage>
	</AppPage>
);

settings.get("/settings", requireLogin, async (c) => {
	const p = c.var.p;
	const owner = isOwner(p);
	const [lines, { devices }, { keys }, users] = await Promise.all([
		listLines(c.env, p),
		listDevices(c.env, p),
		listKeys(c.env, p),
		owner ? listUsers(c.env, p).then((r) => r.users) : null,
	]);
	const note = DONE[c.req.query("done") ?? ""];
	return c.html(
		<SettingsPage c={c} title="Settings">
			<h1>Settings</h1>

			<Card title="Phone lines">
				{lines.map((l) => (
					<Item
						title={l.name}
						facts={[
							l.number && l.number !== l.name ? `${l.number} · ${l.deviceName}` : l.deviceName,
							<>
								{l.online ? "Online" : "Offline"}, last seen <Time ms={l.lastSeenAt} />
							</>,
							`You can ${PERM_NAMES.filter((k) => l.perms[k]).join(", ")}`,
						]}
						actions={
							owner && (
								<form method="post" action={`/settings/lines/${l.id}`}>
									<input class="input" name="label" aria-label={`Name of ${l.name}`} placeholder="Name" value={l.name} />
									<button class="btn">Rename</button>
								</form>
							)
						}
					/>
				))}
				{lines.length === 0 && <p class="muted">No lines yet. Install the app on a phone and connect it in its settings.</p>}
			</Card>

			<Card title="Phones">
				{devices.map((d) => (
					<Item
						title={d.name}
						facts={[
							`${d.username} · ${d.lines.map((l) => l.name).join(", ") || "no lines"}`,
							`${d.paired ? (d.online ? "Online" : "Offline") : "Signed out (sign in on the phone again)"} · ${pushFact(c.env, d.push)}`,
						]}
						actions={
							<form method="post" action={`/settings/devices/${d.id}/remove`}>
								<button class="btn danger" data-confirm={`Unpair ${d.name}? It is signed out and its lines can't send any more. Its messages stay.`} data-confirm-action="Unpair">
									Unpair
								</button>
							</form>
						}
					/>
				))}
				{devices.length === 0 && <p class="muted">No phones paired.</p>}
			</Card>

			<Card title={owner ? "API keys" : "Your API keys"}>
				<p class="muted">
					Keys let agents, CLIs and other apps use the API as a user. See{" "}
					<a href="https://github.com/oxcl/cocoparrot/blob/main/docs/messenger/API.md">docs/messenger/API.md</a>.
				</p>
				{keys.map((k) => (
					<Item
						title={k.name}
						facts={[
							k.username,
							k.lastUsedAt ? (
								<>
									Last used <Time ms={k.lastUsedAt} />
								</>
							) : (
								"Never used"
							),
						]}
						actions={
							<form method="post" action={`/settings/keys/${k.id}/revoke`}>
								<button class="btn danger" data-confirm={`Revoke the key ${k.name}? Whatever uses it stops working at once.`} data-confirm-action="Revoke">
									Revoke
								</button>
							</form>
						}
					/>
				))}
				<form method="post" action="/settings/keys" class="stack divided">
					<h3>New key</h3>
					<div class="form-row">
						<Field label="Name">
							<input class="input" name="name" placeholder="my laptop CLI" required />
						</Field>
						{users && (
							<Field label="For">
								<select class="input" name="user">
									{users
										.filter((u) => !u.disabled)
										.map((u) => (
											<option value={String(u.id)}>{u.username}</option>
										))}
								</select>
							</Field>
						)}
						<button class="btn secondary">Create key</button>
					</div>
				</form>
			</Card>

			{users && (
				<>
					<h2>Users and agents</h2>
					<p class="muted">
						Every user and agent has its own unread state, stars, archive, pins and drafts, shared by all of its own clients. Spam and
						trash are shared. The owner can do everything; others only what is ticked per line.
					</p>
					{users.map((u) => (
						<UserCard u={u} lines={lines} />
					))}
					<Card title="New user">
						<form method="post" action="/settings/users" class="stack">
							<p class="muted">New users start with no permissions; tick them after creating. An agent gets an API key right away.</p>
							<div class="form-row">
								<Field label="Username">
									<input class="input" name="username" autocapitalize="none" autocomplete="off" required />
								</Field>
								<Field label="Kind">
									<select class="input" name="kind">
										<option value="agent">Agent</option>
										<option value="member">Person</option>
									</select>
								</Field>
								<Field label="Password (people; empty = generate)">
									<input class="input" name="password" type="password" autocomplete="new-password" />
								</Field>
								<button class="btn secondary">Create user</button>
							</div>
						</form>
					</Card>
				</>
			)}

			<Card title="Your account">
				<p>
					Signed in as <b>{p.user.username}</b> with your Coco account. Change your password, turn on two-step verification and see your
					sessions in the <a href={c.env.AUTH_CONSOLE_URL}>Coco Auth console</a>.
				</p>
			</Card>
			{note && <Toast>{note}</Toast>}
		</SettingsPage>,
	);
});

function UserCard({ u, lines }: { u: Awaited<ReturnType<typeof listUsers>>["users"][number]; lines: Line[] }) {
	return (
		<Card>
			<Item
				title={u.username}
				facts={[`${u.devices.length} phone(s), ${u.keys.length} key(s)`]}
				actions={
					<>
						<Pill quiet>{u.kind}</Pill>
						{u.disabled && <Pill quiet>disabled</Pill>}
					</>
				}
			/>
			{u.kind !== "owner" && (
				<form method="post" action={`/settings/users/${u.id}`} class="stack divided">
					<table>
						<tr>
							<th>Line</th>
							{PERM_NAMES.map((k) => (
								<th>{k}</th>
							))}
						</tr>
						{[{ id: 0, name: "All lines (now and future)", deviceName: "" }, ...lines].map((l) => (
							<tr>
								<td>
									{l.name}
									{l.deviceName && <span class="muted"> · {l.deviceName}</span>}
								</td>
								{PERM_NAMES.map((k) => (
									<td>
										<input
											type="checkbox"
											name={`${l.id}.${k}`}
											aria-label={`${l.name}: ${k}`}
											checked={!!u.grants.find((g) => g.line === l.id)?.[k]}
										/>
									</td>
								))}
							</tr>
						))}
					</table>
					<div class="actions">
						<button class="btn secondary" name="action" value="grants">
							Save permissions
						</button>
						{u.disabled ? (
							<button class="btn" name="action" value="enable">
								Enable
							</button>
						) : (
							<button class="btn danger" name="action" value="disable" data-confirm={`Disable ${u.username}? Their sessions and keys stop working in every Coco app until enabled again.`} data-confirm-action="Disable">
								Disable
							</button>
						)}
					</div>
				</form>
			)}
			{u.kind === "member" && (
				<form method="post" action={`/settings/users/${u.id}`} class="stack divided">
					<div class="form-row">
						<Field label="New password (12+ characters)">
							<input class="input" name="password" type="password" autocomplete="new-password" minlength={12} required />
						</Field>
						<button class="btn" name="action" value="password">
							Set password
						</button>
					</div>
				</form>
			)}
		</Card>
	);
}

/** A secret the server doesn't keep: this page is the only time it is shown. */
const SecretPage = ({ c, title, secret, children }: { c: Context<WebEnv>; title: string; secret: string; children: Child }) => (
	<SettingsPage c={c} title={title}>
		<Card title={title}>
			<div class="stack">
				<p>Copy it now. It won't be shown again.</p>
				<code class="secret">{secret}</code>
				<p class="muted">{children}</p>
				<div class="actions">
					<a class="btn" href="/settings">
						Back to settings
					</a>
				</div>
			</div>
		</Card>
	</SettingsPage>
);

const keyCreated = (c: Context<WebEnv>, name: string, key: string) =>
	c.html(
		<SecretPage c={c} title={`API key of ${name}`} secret={key}>
			Send it as <code>Authorization: Bearer {key.slice(0, 8)}…</code> to <code>{new URL(c.req.url).origin}/api/v1/…</code>
		</SecretPage>,
	);

settings.post("/settings/keys", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	const k = await createKey(c.env, c.var.p, { name: String(form.name ?? ""), userId: form.user ? Number(form.user) : undefined });
	return keyCreated(c, k.name, k.key);
});

settings.post("/settings/keys/:id/revoke", requireLogin, async (c) => {
	await revokeKey(c.env, c.var.p, Number(c.req.param("id")));
	return done(c, "key");
});

settings.post("/settings/users", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	const u = await createUser(c.env, c.var.p, {
		username: String(form.username ?? ""),
		kind: String(form.kind ?? ""),
		password: form.password ? String(form.password) : undefined,
	});
	if (u.key) return keyCreated(c, `${u.username} (agent)`, u.key.key);
	if (u.password)
		return c.html(
			<SecretPage c={c} title={`Password of ${u.username}`} secret={u.password}>
				Give it to them; they can change it in the Coco Auth console. Then give them permissions in the settings.
			</SecretPage>,
		);
	return done(c, "user");
});

settings.post("/settings/users/:id", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	const id = Number(c.req.param("id"));
	if (form.action === "password") {
		await updateUser(c.env, c.var.p, id, { password: String(form.password ?? "") });
		return done(c, "password");
	}
	if (form.action === "disable" || form.action === "enable") {
		await updateUser(c.env, c.var.p, id, { disabled: form.action === "disable" });
		return done(c, `${form.action}d`);
	}
	const grants = new Map<number, { line: number; read: boolean; send: boolean; organize: boolean }>();
	for (const name of Object.keys(form)) {
		const m = name.match(/^(\d+)\.(read|send|organize)$/);
		if (!m) continue;
		const line = Number(m[1]);
		const g = grants.get(line) ?? { line, read: false, send: false, organize: false };
		g[m[2] as "read" | "send" | "organize"] = true;
		grants.set(line, g);
	}
	// Sending or organizing a line you can't read makes no sense: imply read.
	await updateUser(c.env, c.var.p, id, { grants: [...grants.values()].map((g) => ({ ...g, read: true })) });
	return done(c, "permissions");
});

settings.post("/settings/lines/:id", requireLogin, async (c) => {
	const form = await c.req.parseBody();
	await updateLine(c.env, c.executionCtx, c.var.p, Number(c.req.param("id")), { label: String(form.label ?? "") });
	return done(c, "line");
});

settings.post("/settings/devices/:id/remove", requireLogin, async (c) => {
	await removeDevice(c.env, c.executionCtx, c.var.p, c.req.param("id"));
	return done(c, "device");
});
