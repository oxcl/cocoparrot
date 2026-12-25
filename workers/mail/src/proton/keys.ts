// Proton key handling. Mail bodies are PGP-encrypted to the ADDRESS key; the address key's passphrase ("Token") is itself
// encrypted to the USER key; the user key is locked by bcrypt(password, KeySalt). We unlock once at login and keep the
// unlocked address keys (encrypted with TOKEN_ENC_KEY) so later reads never need the account password again.
import * as openpgp from "openpgp";
import { keyPassphrase } from "./srp";

export interface PKey { ID: string; PrivateKey: string; Token?: string; Primary?: number }

export async function unlockAll(password: string, userKeys: PKey[], salts: { ID: string; KeySalt: string | null }[], addressKeys: PKey[]) {
  const unlockedUser: openpgp.PrivateKey[] = [];
  let pass = "";
  for (const k of userKeys) {
    const salt = salts.find((s) => s.ID === k.ID)?.KeySalt;
    if (!salt) continue;
    const p = keyPassphrase(password, salt);
    try {
      unlockedUser.push(await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: k.PrivateKey }), passphrase: p }));
      pass = pass || p;
    } catch { /* inactive/old key */ }
  }
  if (!unlockedUser.length) throw new Error("could not unlock any Proton user key (wrong password?)");
  const keys: string[] = [];
  for (const k of addressKeys) {
    try {
      let tokenPass = pass; // legacy address keys have no Token: they use the user passphrase directly
      if (k.Token) {
        const { data } = await openpgp.decrypt({ message: await openpgp.readMessage({ armoredMessage: k.Token }), decryptionKeys: unlockedUser, format: "utf8" });
        tokenPass = String(data);
      }
      const open = await openpgp.decryptKey({ privateKey: await openpgp.readPrivateKey({ armoredKey: k.PrivateKey }), passphrase: tokenPass });
      keys.push(open.armor());
    } catch { /* skip keys we cannot unlock */ }
  }
  if (!keys.length) throw new Error("could not unlock any Proton address key");
  return { pass, keys };
}

export async function decryptBody(armoredKeys: string[], armoredMessage: string): Promise<string> {
  const decryptionKeys = await Promise.all(armoredKeys.map((armoredKey) => openpgp.readPrivateKey({ armoredKey })));
  const { data } = await openpgp.decrypt({ message: await openpgp.readMessage({ armoredMessage }), decryptionKeys, format: "utf8" });
  return String(data);
}

/** Attachments: PKESK key packets (from the message metadata) + the encrypted data packet form one PGP message. */
export async function decryptAttachment(armoredKeys: string[], keyPackets: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
  const decryptionKeys = await Promise.all(armoredKeys.map((armoredKey) => openpgp.readPrivateKey({ armoredKey })));
  const joined = new Uint8Array(keyPackets.length + data.length);
  joined.set(keyPackets); joined.set(data, keyPackets.length);
  const { data: out } = await openpgp.decrypt({ message: await openpgp.readMessage({ binaryMessage: joined }), decryptionKeys, format: "binary" });
  return out as Uint8Array;
}
