// Owner tool test with a TEMP key (never the real owner key):
//   node --test tools/owner-server-list.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { generateKeyPairSync, verify as cryptoVerify } from "node:crypto";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const tool = join(dirname(fileURLToPath(import.meta.url)), "owner-server-list.mjs");
const dir = mkdtempSync(join(tmpdir(), "andsv-owner-tool-"));
const file = join(dir, "server-list.json");
const { privateKey, publicKey } = generateKeyPairSync("ed25519");
const keyPath = join(dir, "temp-private-key.pem");
writeFileSync(keyPath, privateKey.export({ format: "pem", type: "pkcs8" }));

const run = (...args) => execFileSync("node", [tool, ...args, "--file", file], { encoding: "utf8" });
const read = () => JSON.parse(readFileSync(file, "utf8"));
const canonical = (l) => JSON.stringify({
  version: l.version,
  servers: l.servers.map((s) => ({ id: s.id, name: s.name, url: s.url, role: s.role })),
});

test("show defaults to bundled v1; add/remove/set-main bump version and sign with temp key", () => {
  assert.match(run("show"), /"version": 1/);

  run("add", "--id", "aws2", "--name", "AWS 2 (mirror)", "--url", "https://aws2.example.test", "--role", "mirror", "--key", keyPath);
  let list = read();
  assert.equal(list.version, 2);
  assert.equal(list.servers.length, 3);
  assert.equal(
    cryptoVerify(null, Buffer.from(canonical(list)), publicKey, Buffer.from(list.signature, "base64")),
    true,
  );

  run("set-main", "--id", "aws", "--key", keyPath);
  list = read();
  assert.equal(list.version, 3);
  assert.equal(list.servers.find((s) => s.role === "main").id, "aws");
  assert.equal(list.servers.filter((s) => s.role === "main").length, 1);

  // Removing the main is refused; removing a mirror works and re-signs.
  assert.throws(() => run("remove", "--id", "aws", "--key", keyPath));
  run("remove", "--id", "aws2", "--key", keyPath);
  list = read();
  assert.equal(list.version, 4);
  assert.equal(list.servers.length, 2);

  // sign on an already-valid list keeps the version (monotonic, no churn).
  run("sign", "--key", keyPath);
  assert.equal(read().version, 4);

  // Unsigned draft flow: mutation without a key, then sign via env var.
  run("add", "--id", "aws3", "--name", "AWS 3 (mirror)", "--url", "https://aws3.example.test", "--role", "mirror");
  list = read();
  assert.equal(list.version, 5);
  assert.equal(list.signature, null);
  execFileSync("node", [tool, "sign", "--file", file], {
    encoding: "utf8",
    env: { ...process.env, ANDSV_OWNER_KEY: keyPath },
  });
  list = read();
  assert.equal(list.version, 5);
  assert.equal(
    cryptoVerify(null, Buffer.from(canonical(list)), publicKey, Buffer.from(list.signature, "base64")),
    true,
  );
});
