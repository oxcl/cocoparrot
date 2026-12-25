#!/usr/bin/env node
// Prints fresh secrets for Coco Auth: a new Ed25519 signing key (private JWK with a kid) and a new pepper secret.
//
//   npm run keygen                 print a new key, a new pepper and a SETUP_TOKEN
//   npm run keygen -- --dev-vars   print a complete .dev.vars file for local development
//
// Rotation: put the new JWK FIRST in AUTH_SIGNING_KEYS and keep the old one after it for at least the access-token
// lifetime (10 minutes); add a new pepper id to PASSWORD_PEPPER.keys and make it "current" (keep old ids).
import { generateKeyPairSync, randomBytes } from "node:crypto";

const today = new Date().toISOString().slice(0, 10);
const kid = `${today}-${randomBytes(4).toString("hex")}`;
const { privateKey } = generateKeyPairSync("ed25519");
const jwk = { ...privateKey.export({ format: "jwk" }), kid, alg: "EdDSA", use: "sig" };
const pepperId = `p${today.replaceAll("-", "")}`;
const pepperSecret = randomBytes(32).toString("base64");
const setupToken = randomBytes(24).toString("base64url");

if (process.argv.includes("--dev-vars")) {
	console.log(`AUTH_SIGNING_KEYS='${JSON.stringify([jwk])}'`);
	console.log(`PASSWORD_PEPPER='${JSON.stringify({ current: pepperId, keys: { [pepperId]: pepperSecret } })}'`);
	console.log(`SETUP_TOKEN='${setupToken}'`);
} else {
	console.log("# New signing key (prepend it to the AUTH_SIGNING_KEYS array; a fresh deploy uses [ <this> ]):");
	console.log(JSON.stringify(jwk));
	console.log("\n# New pepper (add to PASSWORD_PEPPER.keys and set current to its id; a fresh deploy uses exactly this):");
	console.log(JSON.stringify({ current: pepperId, keys: { [pepperId]: pepperSecret } }));
	console.log("\n# A SETUP_TOKEN for creating the owner with POST /v1/setup:");
	console.log(setupToken);
}
