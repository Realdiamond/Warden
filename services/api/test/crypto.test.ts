import { test } from "node:test";
import assert from "node:assert/strict";
import { createCipheriv, randomBytes } from "node:crypto";

// Fixed key, set before importing anything that reads config.
process.env.ANDSV_DB = ":memory:";
process.env.ANDSV_JWT_SECRET = "test-jwt-secret-for-crypto-tests-only";
process.env.ANDSV_ENCRYPTION_KEY =
  "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

const { encryptJson, decryptJson } = await import("../src/crypto.ts");

/** Build a Worker-format blob (iv.ct, tag appended) the way Web Crypto does. */
function workerEncrypt(value: unknown): string {
  const key = Buffer.from(process.env.ANDSV_ENCRYPTION_KEY!, "hex");
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  const pt = Buffer.from(JSON.stringify(value), "utf8");
  const enc = Buffer.concat([cipher.update(pt), cipher.final()]);
  const tag = cipher.getAuthTag();
  const ct = Buffer.concat([enc, tag]);
  return `${iv.toString("base64")}.${ct.toString("base64")}`;
}

test("decryptJson reads Node-format blobs (iv.tag.data)", () => {
  const value = { text: "hello", n: 42 };
  const blob = encryptJson(value);
  assert.equal(blob.split(".").length, 3);
  assert.deepEqual(decryptJson(blob), value);
});

test("decryptJson reads Worker-format blobs (iv.ct, tag appended)", () => {
  const value = { text: "from cloudflare", n: 7 };
  const blob = workerEncrypt(value);
  assert.equal(blob.split(".").length, 2);
  assert.deepEqual(decryptJson(blob), value);
});

test("decryptJson still rejects malformed blobs", () => {
  assert.throws(() => decryptJson("not-a-blob"), /malformed ciphertext/);
  assert.throws(() => decryptJson("a.b.c.d"), /malformed ciphertext/);
  assert.throws(() => decryptJson(""), /malformed ciphertext/);
});
