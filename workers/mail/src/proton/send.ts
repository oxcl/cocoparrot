// Sending through Proton's API (what Proton's own web client and hydroxide do):
//   1. create a draft whose body is encrypted + signed to ourselves,
//   2. fetch each recipient's public key (Proton users -> end-to-end encrypted, everyone else -> cleartext package),
//   3. encrypt the body ONCE with a random session key (data packet), wrap that key per recipient (key packet),
//   4. POST the packages to /mail/v4/messages/{draft}.
import { base64, fromBase64 } from "@coco/worker-kit";
import * as openpgp from "openpgp";
import type { Env } from "../types";
import { pm, pmForm, loadState } from "./api";
import { fetchOne } from "./mailbox";

const b64 = (u: Uint8Array) => base64(u);

/** Parse "A <a@x>, b@y" into Proton's [{Name,Address}] */
export function parseAddrs(s?: string) {
  return (s ?? "").split(",").map((x) => x.trim()).filter(Boolean).map((x) => {
    const m = /^(.*?)\s*<([^>]+)>$/.exec(x);
    return m ? { Name: m[1].replace(/^"|"$/g, ""), Address: m[2].trim() } : { Name: x, Address: x };
  });
}

export interface Packages { Type: number; MIMEType: string; Body: string; Addresses: Record<string, any>; BodyKey?: { Algorithm: string; Key: string }; AttachmentKeys?: Record<string, { Algorithm: string; Key: string }> }
export interface UploadedAtt { id: string; key: Uint8Array }

/** Pure crypto part (unit-testable): body -> package set for the given recipients. */
export async function buildPackages(opts: { body: string; mime: string; signer: openpgp.PrivateKey; recipients: { address: string; publicKey?: openpgp.PublicKey }[]; attachments?: UploadedAtt[] }): Promise<Packages> {
  const key = crypto.getRandomValues(new Uint8Array(32));
  const dataPacket = (await openpgp.encrypt({
    message: await openpgp.createMessage({ text: opts.body }),
    sessionKey: { data: key, algorithm: "aes256" },
    signingKeys: opts.signer, format: "binary",
  })) as Uint8Array;
  const set: Packages = { Type: 0, MIMEType: opts.mime, Body: b64(dataPacket), Addresses: {} };
  for (const r of opts.recipients) {
    if (r.publicKey) {
      const keyPacket = (await openpgp.encryptSessionKey({ data: key, algorithm: "aes256", encryptionKeys: r.publicKey, format: "binary" })) as Uint8Array;
      set.Type |= 1;
      const attPackets: Record<string, string> = {};
      for (const a of opts.attachments ?? []) attPackets[a.id] = b64((await openpgp.encryptSessionKey({ data: a.key, algorithm: "aes256", encryptionKeys: r.publicKey, format: "binary" })) as Uint8Array);
      set.Addresses[r.address] = { Type: 1, BodyKeyPacket: b64(keyPacket), AttachmentKeyPackets: attPackets, Signature: 1 };
    } else {
      set.Type |= 4;
      set.Addresses[r.address] = { Type: 4, Signature: 1 };
      set.BodyKey = { Algorithm: "aes256", Key: b64(key) };
      set.AttachmentKeys = Object.fromEntries((opts.attachments ?? []).map((a) => [a.id, { Algorithm: "aes256", Key: b64(a.key) }]));
    }
  }
  return set;
}

export async function protonSend(env: Env, id: number, b: { to: string; cc?: string; bcc?: string; subject: string; text: string; inReplyTo?: string; attachments?: { filename: string; mimeType: string; data: string }[] }) {
  const acc = await env.DB.prepare("SELECT email FROM accounts WHERE id=?").bind(id).first<{ email: string }>();
  const st = await loadState(env, id);
  const addrs = (await pm<{ Addresses: any[] }>(env, id, "/core/v4/addresses")).Addresses;
  const me = addrs.find((a) => a.Email.toLowerCase() === acc!.email.toLowerCase()) ?? addrs[0];

  // our unlocked key that matches the address's primary key
  const wanted = (await openpgp.readPrivateKey({ armoredKey: (me.Keys.find((k: any) => k.Primary) ?? me.Keys[0]).PrivateKey })).getKeyID().toHex();
  let signer: openpgp.PrivateKey | undefined;
  for (const armoredKey of st.keys) { const k = await openpgp.readPrivateKey({ armoredKey }); if (k.getKeyID().toHex() === wanted) signer = k; }
  if (!signer) throw new Error("sender key not available (reconnect the Proton account)");

  const to = parseAddrs(b.to), cc = parseAddrs(b.cc), bcc = parseAddrs(b.bcc);
  if (!to.length) throw new Error("no recipient");
  const draft = (extra: object) => ({
    ToList: to, CCList: cc, BCCList: bcc, Subject: b.subject, AddressID: me.ID, MIMEType: "text/plain",
    Sender: { Address: me.Email, Name: me.DisplayName || me.Email }, ...extra,
  });
  const selfEncrypted = async (text: string) => (await openpgp.encrypt({
    message: await openpgp.createMessage({ text }), encryptionKeys: signer!.toPublic(), signingKeys: signer!, format: "armored",
  })) as string;

  // parent (thread) lookup for replies
  let parentID: string | undefined;
  if (b.inReplyTo) {
    const q = new URLSearchParams({ ExternalID: b.inReplyTo.replace(/^<|>$/g, ""), AddressID: me.ID, PageSize: "1" });
    parentID = (await pm<{ Messages: { ID: string }[] }>(env, id, `/mail/v4/messages?${q}`)).Messages?.[0]?.ID;
  }

  const created = (await pm<{ Message: { ID: string } }>(env, id, "/mail/v4/messages", {
    method: "POST",
    json: { Message: draft({ Body: await selfEncrypted(""), ExternalID: `${crypto.randomUUID()}@cocoparrot.com` }), ...(parentID ? { ParentID: parentID, Action: 0 } : {}) },
  })).Message;
  const uploaded: UploadedAtt[] = [];
  for (const a of b.attachments ?? []) {
    const key = crypto.getRandomValues(new Uint8Array(32));
    const keyPackets = (await openpgp.encryptSessionKey({ data: key, algorithm: "aes256", encryptionKeys: signer.toPublic(), format: "binary" })) as Uint8Array;
    const bytes = fromBase64(a.data);
    const dataPacket = (await openpgp.encrypt({ message: await openpgp.createMessage({ binary: bytes, filename: a.filename }), sessionKey: { data: key, algorithm: "aes256" }, format: "binary" })) as Uint8Array;
    // Proton requires a detached signature of the file, itself encrypted with the attachment's session key
    // Proton requires a detached signature of the file (binary, unencrypted) alongside the encrypted data
    const sig = (await openpgp.sign({ message: await openpgp.createMessage({ binary: bytes }), signingKeys: signer, detached: true, format: "binary" })) as Uint8Array;
    const fd = new FormData();
    fd.set("Filename", a.filename); fd.set("MessageID", created.ID); fd.set("MIMEType", a.mimeType || "application/octet-stream");
    fd.set("KeyPackets", new Blob([keyPackets]), "KeyPackets.pgp"); fd.set("DataPacket", new Blob([dataPacket]), "DataPacket.pgp"); fd.set("Signature", new Blob([sig]), "Signature.pgp");
    const att = await pmForm(env, id, "/mail/v4/attachments", fd);
    uploaded.push({ id: att.Attachment.ID, key });
  }
  await pm(env, id, `/mail/v4/messages/${created.ID}`, { method: "PUT", json: { Message: draft({ Body: await selfEncrypted(b.text) }) } });

  const recipients = [] as { address: string; publicKey?: openpgp.PublicKey }[];
  for (const r of [...to, ...cc, ...bcc]) {
    const k = await pm<{ Keys: { PublicKey: string; Flags?: number }[] }>(env, id, `/core/v4/keys?Email=${encodeURIComponent(r.Address)}`);
    const usable = (k.Keys ?? []).find((x) => x.Flags === undefined || (x.Flags & 2)) ?? k.Keys?.[0]; // flag 2 = may be used to encrypt
    recipients.push({ address: r.Address, publicKey: usable ? await openpgp.readKey({ armoredKey: usable.PublicKey }) : undefined });
  }
  const pkg = await buildPackages({ body: b.text, mime: "text/plain", signer, recipients, attachments: uploaded });
  const sent = await pm<{ Sent: { ID: string } }>(env, id, `/mail/v4/messages/${created.ID}`, { method: "POST", json: { Packages: [pkg] } });
  await fetchOne(env, id, sent.Sent.ID).catch(() => {});
  return { id: sent.Sent.ID };
}
