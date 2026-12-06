#!/usr/bin/env node
// Owner tool for the signed server list — the ONLY way servers enter the pipeline.
//
//   node tools/owner-server-list.mjs show [--file server-list.json]
//   node tools/owner-server-list.mjs add --id aws2 --name "AWS 2 (mirror)" \
//        --url https://example.cloudfront.net --role mirror [--file f] [--key key.pem]
//   node tools/owner-server-list.mjs remove --id aws2 [--file f] [--key key.pem]
//   node tools/owner-server-list.mjs set-main --id aws [--file f] [--key key.pem]
//   node tools/owner-server-list.mjs sign [--file f] [--key key.pem]
//
// The private key comes from --key or $ANDSV_OWNER_KEY and must NEVER be
// committed to the repo. Mutations bump the version monotonically and re-sign
// when a key is available; without a key they save an unsigned draft
// (signature: null) for a later `sign`. Canonical signed bytes:
// JSON.stringify({version, servers}) with server keys id,name,url,role in order.
import { createPrivateKey, createPublicKey, sign as cryptoSign, verify as cryptoVerify } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const OWNER_PUBLIC_KEY_BASE64 = "DpacGyBxsOx53VzEUJQjgpV6/rY7m32BLTGfpqx+s1Q=";
const BUNDLED_V1 = {
  version: 1,
  servers: [
    { id: "cloudflare", name: "Cloudflare (main)", url: "https://andsv-api.homegoing.workers.dev", role: "main" },
    { id: "aws", name: "AWS (mirror)", url: "https://d1yiq28wlvp26a.cloudfront.net", role: "mirror" },
  ],
  signature: "QOyIPAPJB6yH9eM6u/N90rqxeojggAvHAu0UBkkLv/hISCD2gVKnFE8vM1L3/8h3BUINJyQYHIRB59+ADqonAQ==",
};

function fail(msg) {
  console.error(`error: ${msg}`);
  process.exit(1);
}

function parseArgs(argv) {
  const [command, ...rest] = argv;
  const opts = {};
  for (let i = 0; i < rest.length; i++) {
    const a = rest[i];
    if (a.startsWith("--")) {
      const key = a.slice(2);
      const value = rest[i + 1];
      if (value === undefined || value.startsWith("--")) fail(`--${key} needs a value`);
      opts[key] = value;
      i++;
    } else {
      fail(`unexpected argument: ${a}`);
    }
  }
  return { command, opts };
}

function canonical(list) {
  return JSON.stringify({
    version: list.version,
    servers: list.servers.map((s) => ({ id: s.id, name: s.name, url: s.url, role: s.role })),
  });
}

/** Structural validation mirroring packages/shared validateSignedServerList. */
function validate(list, { requireSignature = true } = {}) {
  const errors = [];
  if (!Number.isInteger(list.version) || list.version < 1) errors.push("version must be a positive integer");
  if (!Array.isArray(list.servers) || list.servers.length < 1 || list.servers.length > 10) {
    errors.push("servers must be an array of 1..10 entries");
    return errors;
  }
  const ids = new Set();
  const urls = new Set();
  let mains = 0;
  for (const s of list.servers) {
    if (!/^[a-z0-9][a-z0-9_-]{0,63}$/.test(s.id ?? "")) errors.push(`bad server id: ${s.id}`);
    else if (ids.has(s.id)) errors.push(`duplicate server id: ${s.id}`);
    else ids.add(s.id);
    if (!s.name || typeof s.name !== "string" || s.name.length > 80) errors.push(`bad name for ${s.id}`);
    if (s.role !== "main" && s.role !== "mirror") errors.push(`bad role for ${s.id}: ${s.role}`);
    else if (s.role === "main") mains++;
    let parsed;
    try { parsed = new URL(s.url); } catch { errors.push(`bad url for ${s.id}: ${s.url}`); continue; }
    if (parsed.protocol !== "https:" || parsed.username || parsed.password || parsed.search || parsed.hash ||
        (parsed.pathname !== "/" && parsed.pathname !== "") || s.url.endsWith("/")) {
      errors.push(`url for ${s.id} must be an https origin with no trailing slash/path/query: ${s.url}`);
      continue;
    }
    if (urls.has(parsed.origin)) errors.push(`duplicate server url: ${s.url}`);
    else urls.add(parsed.origin);
  }
  if (mains !== 1) errors.push(`exactly one server must be main (found ${mains})`);
  if (requireSignature) {
    const sig = typeof list.signature === "string" ? Buffer.from(list.signature, "base64") : Buffer.alloc(0);
    if (sig.length !== 64) errors.push("signature must be base64 for a 64-byte Ed25519 signature");
  }
  return errors;
}

function warnCount(list) {
  if (list.servers.length < 2 || list.servers.length > 3) {
    console.error(`warning: ${list.servers.length} server(s) — expected 2-3 (1 main + 1-2 mirrors)`);
  }
}

function loadList(file) {
  if (!existsSync(file)) return structuredClone(BUNDLED_V1);
  let parsed;
  try { parsed = JSON.parse(readFileSync(file, "utf8")); } catch { fail(`${file} is not valid JSON`); }
  if (!parsed || typeof parsed !== "object" || !Array.isArray(parsed.servers)) fail(`${file} is not a server list`);
  return parsed;
}

function loadKey(opts) {
  const path = opts.key || process.env.ANDSV_OWNER_KEY;
  if (!path) return null;
  if (!existsSync(path)) fail(`private key not found: ${path}`);
  let key;
  try { key = createPrivateKey(readFileSync(path, "utf8")); } catch { fail(`could not read private key: ${path}`); }
  if (key.asymmetricKeyType !== "ed25519") fail(`private key is not Ed25519: ${path}`);
  // Warn (don't block: tests use temp keys) if this isn't the owner key clients trust.
  const spki = createPublicKey(key).export({ format: "der", type: "spki" });
  const raw = spki.subarray(spki.length - 32).toString("base64");
  if (raw !== OWNER_PUBLIC_KEY_BASE64) {
    console.error("warning: this key does NOT match the owner public key bundled in clients; they will reject lists signed with it");
  }
  return key;
}

function signatureValid(list, key) {
  if (typeof list.signature !== "string") return false;
  try {
    return cryptoVerify(null, Buffer.from(canonical(list)), createPublicKey(key), Buffer.from(list.signature, "base64"));
  } catch { return false; }
}

function signList(list, key) {
  list.signature = cryptoSign(null, Buffer.from(canonical(list)), key).toString("base64");
}

function printResult(list, file, signed) {
  console.log(JSON.stringify(list, null, 2));
  console.log("");
  if (!signed) {
    console.log(`Unsigned draft saved to ${file}. Sign it with:`);
    console.log(`  ANDSV_OWNER_KEY=/path/to/owner-private-key.pem node tools/owner-server-list.mjs sign --file ${file}`);
    return;
  }
  console.log("Signed. To roll this list out:");
  console.log("1. Set it on EVERY server (main + mirrors) and restart/redeploy:");
  console.log(`   ANDSV_SERVER_LIST_JSON='${JSON.stringify(list)}'`);
  console.log("   Node/AWS: environment variable. Worker: [vars] in wrangler.toml or `wrangler secret put ANDSV_SERVER_LIST_JSON`.");
  console.log("2. And/or commit it as the bundled list: BUNDLED_SIGNED_SERVER_LIST in packages/shared/src/server-list.ts");
  console.log("   (plus the Android bundled copy), so fresh installs start from it.");
  console.log("Phones pick up the new version from GET /v1/server-list and auto-enroll on new mirrors.");
}

function save(file, list) {
  writeFileSync(file, JSON.stringify(list, null, 2) + "\n");
}

const { command, opts } = parseArgs(process.argv.slice(2));
const file = opts.file || join(dirname(fileURLToPath(import.meta.url)), "server-list.json");
const list = loadList(file);

switch (command) {
  case "show": {
    const errors = validate(list, { requireSignature: false });
    if (errors.length) fail(errors.join("; "));
    warnCount(list);
    console.log(JSON.stringify(list, null, 2));
    console.log(list.signature ? "\n(signed)" : "\n(unsigned draft — run `sign` with the owner key)");
    break;
  }
  case "add": {
    const { id, name, url, role } = opts;
    if (!id || !name || !url || !role) fail("add needs --id --name --url --role");
    if (list.servers.some((s) => s.id === id)) fail(`server id already exists: ${id}`);
    if (role === "main") {
      for (const s of list.servers) if (s.role === "main") { s.role = "mirror"; console.error(`note: ${s.id} demoted to mirror`); }
    }
    list.servers.push({ id, name, url: url.replace(/\/+$/, ""), role });
    list.version += 1;
    list.signature = null;
    const errors = validate(list, { requireSignature: false });
    if (errors.length) fail(errors.join("; "));
    warnCount(list);
    const key = loadKey(opts);
    if (key) signList(list, key);
    save(file, list);
    printResult(list, file, Boolean(key));
    break;
  }
  case "remove": {
    if (!opts.id) fail("remove needs --id");
    const target = list.servers.find((s) => s.id === opts.id);
    if (!target) fail(`no such server: ${opts.id}`);
    if (target.role === "main") fail("cannot remove the main server; set-main another server first");
    list.servers = list.servers.filter((s) => s.id !== opts.id);
    list.version += 1;
    list.signature = null;
    const errors = validate(list, { requireSignature: false });
    if (errors.length) fail(errors.join("; "));
    warnCount(list);
    const key = loadKey(opts);
    if (key) signList(list, key);
    save(file, list);
    printResult(list, file, Boolean(key));
    break;
  }
  case "set-main": {
    if (!opts.id) fail("set-main needs --id");
    if (!list.servers.some((s) => s.id === opts.id)) fail(`no such server: ${opts.id}`);
    for (const s of list.servers) s.role = s.id === opts.id ? "main" : "mirror";
    list.version += 1;
    list.signature = null;
    const errors = validate(list, { requireSignature: false });
    if (errors.length) fail(errors.join("; "));
    warnCount(list);
    const key = loadKey(opts);
    if (key) signList(list, key);
    save(file, list);
    printResult(list, file, Boolean(key));
    break;
  }
  case "sign": {
    const key = loadKey(opts);
    if (!key) fail("sign needs the owner private key: --key <path> or ANDSV_OWNER_KEY=<path> (never commit it)");
    const errors = validate(list, { requireSignature: false });
    if (errors.length) fail(errors.join("; "));
    warnCount(list);
    // Bump monotonically when re-signing edited content. Unsigned drafts were
    // already bumped by the mutation command; an already-valid list is kept.
    if (list.signature && !signatureValid(list, key)) list.version += 1;
    signList(list, key);
    save(file, list);
    printResult(list, file, true);
    break;
  }
  default:
    console.error("usage: owner-server-list.mjs <show|add|remove|set-main|sign> [--file f] [--key key.pem] [--id id] [--name name] [--url url] [--role main|mirror]");
    process.exit(1);
}
