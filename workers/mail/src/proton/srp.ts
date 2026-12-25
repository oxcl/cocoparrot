// Proton's SRP-6a login (auth version 4) and key-passphrase derivation.
// Pure TypeScript (BigInt + WebCrypto + bcryptjs) so the same code runs in the browser, in a Worker and in Node.
import bcrypt from "bcryptjs";
import { base64, fromBase64 } from "@coco/worker-kit";

const BYTES = 256; // 2048-bit modulus
const BCRYPT_B64 = "./ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

const concat = (...parts: Uint8Array[]) => {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
};
const b64d = fromBase64;
const b64e = (b: Uint8Array) => base64(b);
const leToBig = (b: Uint8Array) => { let x = 0n; for (let i = b.length - 1; i >= 0; i--) x = (x << 8n) | BigInt(b[i]); return x; };
const bigToLe = (x: bigint, len = BYTES) => { const o = new Uint8Array(len); for (let i = 0; i < len; i++) { o[i] = Number(x & 0xffn); x >>= 8n; } return o; };
function modPow(base: bigint, exp: bigint, mod: bigint) {
  let r = 1n; base %= mod;
  while (exp > 0n) { if (exp & 1n) r = (r * base) % mod; base = (base * base) % mod; exp >>= 1n; }
  return r;
}
const sha512 = async (b: Uint8Array) => new Uint8Array(await crypto.subtle.digest("SHA-512", b));
/** Proton's "expandHash": 4 x SHA-512 with a counter byte, 256 bytes total. */
async function expandHash(input: Uint8Array) {
  return concat(...(await Promise.all([0, 1, 2, 3].map((i) => sha512(concat(input, new Uint8Array([i])))))));
}

function bcryptSaltString(salt16: Uint8Array) {
  // bcrypt's own base64 variant, no padding: 16 bytes -> 22 chars
  let out = "", bits = 0, acc = 0;
  for (const byte of salt16) {
    acc = (acc << 8) | byte; bits += 8;
    while (bits >= 6) { out += BCRYPT_B64[(acc >> (bits - 6)) & 63]; bits -= 6; }
  }
  if (bits > 0) out += BCRYPT_B64[(acc << (6 - bits)) & 63];
  return "$2y$10$" + out.slice(0, 22);
}
const bcryptHash = (password: string, salt16: Uint8Array) => bcrypt.hashSync(password, bcryptSaltString(salt16));

/** The signed modulus arrives as a PGP clear-signed message; the number is the base64 body. (Signature NOT verified here.) */
export function parseModulus(clearsigned: string): Uint8Array {
  const body = clearsigned.split(/\r?\n\r?\n/)[1].split("-----BEGIN PGP SIGNATURE-----")[0];
  return b64d(body.replace(/\s+/g, ""));
}

const PROTON = new TextEncoder().encode("proton");

/** x = expandHash(bcrypt(password, salt||"proton") || modulus) */
export async function hashPasswordV4(password: string, saltB64: string, modulus: Uint8Array) {
  const salt = concat(b64d(saltB64), PROTON); // 10 + 6 = 16 bytes
  const hash = bcryptHash(password, salt);
  return expandHash(concat(new TextEncoder().encode(hash), modulus));
}

export interface AuthInfo { Modulus: string; ServerEphemeral: string; Salt: string; SRPSession: string; Version: number }

export async function generateProofs(info: AuthInfo, password: string) {
  if (info.Version < 3) throw new Error(`unsupported Proton auth version ${info.Version}`);
  const modulusArr = parseModulus(info.Modulus);
  const N = leToBig(modulusArr);
  const serverEphArr = b64d(info.ServerEphemeral);
  const B = leToBig(serverEphArr);
  const xArr = await hashPasswordV4(password, info.Salt, modulusArr);
  const x = leToBig(xArr);
  const g = 2n;
  const k = leToBig(await expandHash(concat(bigToLe(g), modulusArr))) % N;

  let a: bigint, A: bigint, u: bigint, clientEphArr: Uint8Array;
  do {
    a = leToBig(crypto.getRandomValues(new Uint8Array(BYTES)));
    A = modPow(g, a, N);
    clientEphArr = bigToLe(A);
    u = leToBig(await expandHash(concat(clientEphArr, serverEphArr)));
  } while (u === 0n || A === 0n);

  let sub = (B - ((modPow(g, x, N) * k) % N)) % N;
  if (sub < 0n) sub += N;
  const exp = (u * x + a) % (N - 1n);
  const sessionArr = bigToLe(modPow(sub, exp, N));
  const clientProof = await expandHash(concat(clientEphArr, serverEphArr, sessionArr));
  const expectedServerProof = await expandHash(concat(clientEphArr, clientProof, sessionArr));
  return { clientEphemeral: b64e(clientEphArr), clientProof: b64e(clientProof), expectedServerProof: b64e(expectedServerProof) };
}

/** Mailbox key passphrase: last 31 chars of bcrypt(password, keySalt). */
export function keyPassphrase(password: string, keySaltB64: string) {
  return bcryptHash(password, b64d(keySaltB64)).slice(-31);
}
