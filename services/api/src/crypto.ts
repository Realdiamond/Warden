import {
  createCipheriv,
  createDecipheriv,
  createHash,
  randomBytes,
  scryptSync,
  timingSafeEqual,
} from "node:crypto";
import { config } from "./config.ts";

const KEY = Buffer.from(config.encryptionKeyHex, "hex"); // 32 bytes for AES-256
// Optional second key: the Cloudflare Worker encryption key. Copied Cloudflare
// payloads were locked with it, while new AWS uploads use KEY above. When set,
// decryptJson tries KEY first and falls back to this key, so both sets open
// without converting stored data.
const KEY_CF = config.encryptionKeyHexCf
  ? Buffer.from(config.encryptionKeyHexCf, "hex")
  : null;

// --- Encryption at rest (AES-256-GCM) for sensitive payloads -----------------

export function encryptJson(value: unknown): string {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", KEY, iv);
  const plaintext = Buffer.from(JSON.stringify(value), "utf8");
  const enc = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  const tag = cipher.getAuthTag();
  return [iv.toString("base64"), tag.toString("base64"), enc.toString("base64")].join(".");
}

function tryDecryptWithKey(blob: string, key: Buffer): unknown {
  const parts = blob.split(".");
  if (parts.length === 3) {
    // Node format: iv.tag.data (auth tag stored separately).
    const [ivB, tagB, dataB] = parts;
    if (!ivB || !tagB || dataB === undefined) throw new Error("malformed ciphertext");
    const decipher = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    decipher.setAuthTag(Buffer.from(tagB, "base64"));
    const dec = Buffer.concat([decipher.update(Buffer.from(dataB, "base64")), decipher.final()]);
    return JSON.parse(dec.toString("utf8")) as unknown;
  }
  if (parts.length === 2) {
    // Worker format: iv.ct (Web Crypto appends the 16-byte auth tag to the
    // ciphertext). Cloudflare-encrypted payloads copied to AWS use this shape;
    // reading them must not require converting the stored data.
    const [ivB, ctB] = parts;
    if (!ivB || !ctB) throw new Error("malformed ciphertext");
    const ct = Buffer.from(ctB, "base64");
    if (ct.length < 16) throw new Error("malformed ciphertext");
    const tag = ct.subarray(ct.length - 16);
    const data = ct.subarray(0, ct.length - 16);
    const decipher = createDecipheriv("aes-256-gcm", key, Buffer.from(ivB, "base64"));
    decipher.setAuthTag(tag);
    const dec = Buffer.concat([decipher.update(data), decipher.final()]);
    return JSON.parse(dec.toString("utf8")) as unknown;
  }
  throw new Error("malformed ciphertext");
}

export function decryptJson<T = unknown>(blob: string): T {
  try {
    return tryDecryptWithKey(blob, KEY) as T;
  } catch (e) {
    // If the primary key fails authentication and a Cloudflare key is set,
    // try it. This opens copied Cloudflare payloads without touching the
    // AWS-native data. A malformed blob throws the same way from both keys,
    // so only retry when the first attempt got far enough to authenticate.
    if (KEY_CF && e instanceof Error && e.message !== "malformed ciphertext") {
      return tryDecryptWithKey(blob, KEY_CF) as T;
    }
    throw e;
  }
}

// --- Password hashing (scrypt) ----------------------------------------------

export function hashPassword(password: string): string {
  const salt = randomBytes(16);
  const derived = scryptSync(password, salt, 64);
  return `scrypt$${salt.toString("base64")}$${derived.toString("base64")}`;
}

export function verifyPassword(password: string, stored: string): boolean {
  const [scheme, saltB, hashB] = stored.split("$");
  if (scheme !== "scrypt" || !saltB || !hashB) return false;
  const expected = Buffer.from(hashB, "base64");
  const derived = scryptSync(password, Buffer.from(saltB, "base64"), expected.length);
  return expected.length === derived.length && timingSafeEqual(expected, derived);
}

// --- Tokens & codes ----------------------------------------------------------

/** High-entropy opaque bearer (e.g. a device token). */
export function randomToken(bytes = 32): string {
  return randomBytes(bytes).toString("base64url");
}

/** 8-digit human-typeable pairing code. */
export function randomPairCode(): string {
  const n = randomBytes(4).readUInt32BE(0) % 100_000_000;
  return n.toString().padStart(8, "0");
}

/** Store only a hash of high-entropy tokens. SHA-256 is right here: the input is already random,
 * so there is nothing to brute-force, and lookups stay fast. */
export function hashToken(token: string): string {
  return createHash("sha256").update(token).digest("base64");
}
