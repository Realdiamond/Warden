/**
 * Owner-signed server list.
 *
 * The dashboard only ever talks to servers named in a list signed with the owner's
 * Ed25519 key (public half below; the private half never ships). Parents cannot add
 * or remove servers: a newer list can only arrive as a validly signed, higher-version
 * document from `GET /v1/server-list` on a server already in the current list.
 *
 * Verification is pure TypeScript (BigInt Ed25519 + SHA-512, no dependencies) so it
 * works in any browser context, including non-secure local development origins where
 * WebCrypto subtle would be unavailable. All inputs are public, so the scalar
 * multiplication does not need to be constant-time.
 */

export type ServerRole = "main" | "mirror";

export interface SignedServer {
  id: string;
  name: string;
  url: string;
  role: ServerRole;
}

export interface SignedServerList {
  version: number;
  servers: SignedServer[];
  signature: string;
}

/** Owner's Ed25519 public key, raw 32 bytes, base64. */
export const OWNER_SERVER_LIST_PUBLIC_KEY_B64 = "DpacGyBxsOx53VzEUJQjgpV6/rY7m32BLTGfpqx+s1Q=";

/**
 * Bundled fallback (v1), used until a newer signed list is fetched and cached.
 * Canonical signed bytes are JSON.stringify({ version, servers }) with each
 * server's keys in id, name, url, role order — see canonicalServerListBytes.
 */
export const BUNDLED_SIGNED_SERVER_LIST: SignedServerList = {
  version: 1,
  servers: [
    { id: "cloudflare", name: "Cloudflare (main)", url: "https://andsv-api.homegoing.workers.dev", role: "main" },
    { id: "aws", name: "AWS (mirror)", url: "https://d1yiq28wlvp26a.cloudfront.net", role: "mirror" },
  ],
  signature: "QOyIPAPJB6yH9eM6u/N90rqxeojggAvHAu0UBkkLv/hISCD2gVKnFE8vM1L3/8h3BUINJyQYHIRB59+ADqonAQ==",
};

export const SERVER_LIST_CACHE_KEY = "andsv_signed_server_list";

const MAX_SERVERS = 20;
const MAX_LIST_BYTES = 64 * 1024;

/* ------------------------------------------------------------------ base64 */

const B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

function decodeBase64(raw: string): Uint8Array | null {
  if (raw.length === 0 || raw.length % 4 !== 0) return null;
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(raw)) return null;
  const padding = raw.endsWith("==") ? 2 : raw.endsWith("=") ? 1 : 0;
  const out = new Uint8Array((raw.length / 4) * 3 - padding);
  let o = 0;
  for (let i = 0; i < raw.length; i += 4) {
    const vals: number[] = [];
    for (let j = 0; j < 4; j++) {
      const ch = raw[i + j];
      vals.push(ch === "=" ? 0 : B64_ALPHABET.indexOf(ch));
    }
    const triple = (vals[0] << 18) | (vals[1] << 12) | (vals[2] << 6) | vals[3];
    if (o < out.length) out[o++] = (triple >> 16) & 0xff;
    if (o < out.length) out[o++] = (triple >> 8) & 0xff;
    if (o < out.length) out[o++] = triple & 0xff;
  }
  return out;
}

/* ------------------------------------------------------------------ SHA-512 */

// FIPS 180-4 constants, derived rather than transcribed: the initial hash values are
// the fractional parts of the square roots of the first 8 primes, and the round
// constants the fractional parts of the cube roots of the first 80 primes, each
// scaled by 2^64. Integer roots keep this exact.
function firstPrimes(count: number): number[] {
  const primes: number[] = [];
  for (let n = 2; primes.length < count; n++) {
    if (primes.every((p) => p * p > n || n % p !== 0)) primes.push(n);
  }
  return primes;
}

function integerRoot(value: bigint, degree: bigint): bigint {
  const bitLength = BigInt(value.toString(2).length);
  let x = 1n << ((bitLength + degree - 1n) / degree);
  for (;;) {
    const y = ((degree - 1n) * x + value / x ** (degree - 1n)) / degree;
    if (y >= x) return x;
    x = y;
  }
}

const MASK64 = (1n << 64n) - 1n;
const SHA512_H0: bigint[] = firstPrimes(8).map(
  (p) => integerRoot(BigInt(p) << 128n, 2n) & MASK64,
);
const SHA512_K: bigint[] = firstPrimes(80).map(
  (p) => integerRoot(BigInt(p) << 192n, 3n) & MASK64,
);

function rotr64(x: bigint, n: number): bigint {
  const s = BigInt(n);
  return ((x >> s) | (x << (64n - s))) & MASK64;
}

export function sha512(message: Uint8Array): Uint8Array {
  const bitLength = BigInt(message.length) * 8n;
  const paddedLength = Math.ceil((message.length + 17) / 128) * 128;
  const padded = new Uint8Array(paddedLength);
  padded.set(message);
  padded[message.length] = 0x80;
  for (let i = 0; i < 16; i++) {
    padded[paddedLength - 1 - i] = Number((bitLength >> BigInt(i * 8)) & 0xffn);
  }

  const h = [...SHA512_H0];
  const w = new Array<bigint>(80);
  for (let block = 0; block < paddedLength; block += 128) {
    for (let t = 0; t < 80; t++) {
      if (t < 16) {
        let word = 0n;
        for (let i = 0; i < 8; i++) word = (word << 8n) | BigInt(padded[block + t * 8 + i]);
        w[t] = word;
      } else {
        const s0 = rotr64(w[t - 15], 1) ^ rotr64(w[t - 15], 8) ^ (w[t - 15] >> 7n);
        const s1 = rotr64(w[t - 2], 19) ^ rotr64(w[t - 2], 61) ^ (w[t - 2] >> 6n);
        w[t] = (w[t - 16] + s0 + w[t - 7] + s1) & MASK64;
      }
    }
    let [a, b, c, d, e, f, g, hh] = h;
    for (let t = 0; t < 80; t++) {
      const sum1 = rotr64(e, 14) ^ rotr64(e, 18) ^ rotr64(e, 41);
      const ch = (e & f) ^ (~e & g);
      const temp1 = (hh + sum1 + ch + SHA512_K[t] + w[t]) & MASK64;
      const sum0 = rotr64(a, 28) ^ rotr64(a, 34) ^ rotr64(a, 39);
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const temp2 = (sum0 + maj) & MASK64;
      hh = g; g = f; f = e; e = (d + temp1) & MASK64;
      d = c; c = b; b = a; a = (temp1 + temp2) & MASK64;
    }
    const vars = [a, b, c, d, e, f, g, hh];
    for (let i = 0; i < 8; i++) h[i] = (h[i] + vars[i]) & MASK64;
  }

  const out = new Uint8Array(64);
  h.forEach((word, i) => {
    for (let j = 0; j < 8; j++) out[i * 8 + j] = Number((word >> BigInt((7 - j) * 8)) & 0xffn);
  });
  return out;
}

/* ------------------------------------------------------------------ Ed25519 */

const P = (1n << 255n) - 19n;
const L = (1n << 252n) + 27742317777372353535851937790883648493n;

function mod(a: bigint): bigint {
  const r = a % P;
  return r >= 0n ? r : r + P;
}

function powMod(base: bigint, exponent: bigint): bigint {
  let result = 1n;
  let b = mod(base);
  let e = exponent;
  while (e > 0n) {
    if (e & 1n) result = mod(result * b);
    b = mod(b * b);
    e >>= 1n;
  }
  return result;
}

function inv(a: bigint): bigint {
  return powMod(a, P - 2n);
}

// Twisted Edwards curve -x^2 + y^2 = 1 + d x^2 y^2 (a = -1), extended coordinates.
const D = mod(-121665n * inv(121666n));
const SQRT_M1 = powMod(2n, (P - 1n) / 4n);

interface Point {
  x: bigint;
  y: bigint;
  z: bigint;
  t: bigint;
}

const IDENTITY: Point = { x: 0n, y: 1n, z: 1n, t: 0n };

function recoverX(y: bigint, sign: bigint): bigint | null {
  const y2 = mod(y * y);
  const xx = mod((y2 - 1n) * inv(mod(D * y2 + 1n)));
  let x = powMod(xx, (P + 3n) / 8n);
  if (mod(x * x - xx) !== 0n) x = mod(x * SQRT_M1);
  if (mod(x * x - xx) !== 0n) return null;
  if (x === 0n && sign === 1n) return null;
  if ((x & 1n) !== sign) x = P - x;
  return x;
}

function decodePoint(bytes: Uint8Array): Point | null {
  if (bytes.length !== 32) return null;
  let y = 0n;
  for (let i = 31; i >= 0; i--) y = (y << 8n) | BigInt(bytes[i]);
  const sign = y >> 255n;
  y &= (1n << 255n) - 1n;
  if (y >= P) return null; // non-canonical encoding
  const x = recoverX(y, sign);
  if (x === null) return null;
  return { x, y, z: 1n, t: mod(x * y) };
}

function pointAdd(p1: Point, p2: Point): Point {
  const a = mod((p1.y - p1.x) * (p2.y - p2.x));
  const b = mod((p1.y + p1.x) * (p2.y + p2.x));
  const c = mod(2n * D * p1.t * p2.t);
  const d = mod(2n * p1.z * p2.z);
  const e = mod(b - a);
  const f = mod(d - c);
  const g = mod(d + c);
  const h = mod(b + a);
  return { x: mod(e * f), y: mod(g * h), z: mod(f * g), t: mod(e * h) };
}

function pointDouble(p1: Point): Point {
  const a = mod(p1.x * p1.x);
  const b = mod(p1.y * p1.y);
  const c = mod(2n * p1.z * p1.z);
  const d = mod(-a);
  const e = mod((p1.x + p1.y) * (p1.x + p1.y) - a - b);
  const g = mod(d + b);
  const f = mod(g - c);
  const h = mod(d - b);
  return { x: mod(e * f), y: mod(g * h), z: mod(f * g), t: mod(e * h) };
}

function scalarMult(point: Point, scalar: bigint): Point {
  let result: Point = IDENTITY;
  let addend = point;
  let s = scalar;
  while (s > 0n) {
    if (s & 1n) result = pointAdd(result, addend);
    addend = pointDouble(addend);
    s >>= 1n;
  }
  return result;
}

function pointsEqual(p1: Point, p2: Point): boolean {
  return mod(p1.x * p2.z - p2.x * p1.z) === 0n && mod(p1.y * p2.z - p2.y * p1.z) === 0n;
}

function isIdentity(point: Point): boolean {
  return pointsEqual(point, IDENTITY);
}

/** Prime-order subgroup member (and not the identity): rejects small-order points. */
function inPrimeSubgroup(point: Point): boolean {
  return !isIdentity(point) && isIdentity(scalarMult(point, L));
}

const BASE_POINT: Point = (() => {
  const y = mod(4n * inv(5n));
  const x = recoverX(y, 0n);
  if (x === null) throw new Error("Ed25519 base point recovery failed");
  return { x, y, z: 1n, t: mod(x * y) };
})();

function littleEndianInt(bytes: Uint8Array): bigint {
  let value = 0n;
  for (let i = bytes.length - 1; i >= 0; i--) value = (value << 8n) | BigInt(bytes[i]);
  return value;
}

/** RFC 8032 verification: [S]B = R + [SHA-512(R || A || M)]A, with S < L. */
export function verifyEd25519Signature(
  publicKey: Uint8Array,
  message: Uint8Array,
  signature: Uint8Array,
): boolean {
  if (publicKey.length !== 32 || signature.length !== 64) return false;
  const a = decodePoint(publicKey);
  const rBytes = signature.slice(0, 32);
  const r = decodePoint(rBytes);
  if (!a || !r) return false;
  if (!inPrimeSubgroup(a) || !inPrimeSubgroup(r)) return false;
  const s = littleEndianInt(signature.slice(32));
  if (s >= L) return false;
  const hashInput = new Uint8Array(64 + message.length);
  hashInput.set(rBytes, 0);
  hashInput.set(publicKey, 32);
  hashInput.set(message, 64);
  const k = littleEndianInt(sha512(hashInput));
  return pointsEqual(scalarMult(BASE_POINT, s), pointAdd(r, scalarMult(a, k)));
}

/* ------------------------------------------------------- list validation */

/** Exact bytes the owner signs: keys in id, name, url, role order, no signature field. */
export function canonicalServerListBytes(list: Pick<SignedServerList, "version" | "servers">): Uint8Array {
  const canonical = JSON.stringify({
    version: list.version,
    servers: list.servers.map((s) => ({ id: s.id, name: s.name, url: s.url, role: s.role })),
  });
  return new TextEncoder().encode(canonical);
}

function normalizedUrlKey(url: URL): string {
  return url.origin + url.pathname.replace(/\/+$/, "");
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/**
 * Structural checks plus signature verification. Returns a clean copy (unknown
 * fields stripped) or null for anything malformed, non-HTTPS, duplicated,
 * without exactly one main, or not signed by the owner key.
 */
export function validateSignedServerList(input: unknown): SignedServerList | null {
  if (!isRecord(input)) return null;
  const { version, servers, signature } = input;
  if (typeof version !== "number" || !Number.isSafeInteger(version) || version < 1 || version > 1_000_000) {
    return null;
  }
  if (!Array.isArray(servers) || servers.length < 1 || servers.length > MAX_SERVERS) return null;
  if (typeof signature !== "string") return null;

  const ids = new Set<string>();
  const urls = new Set<string>();
  let mains = 0;
  const clean: SignedServer[] = [];
  for (const entry of servers) {
    if (!isRecord(entry)) return null;
    const { id, name, url, role } = entry;
    if (typeof id !== "string" || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(id)) return null;
    if (typeof name !== "string" || name !== name.trim() || name.length < 1 || name.length > 80) return null;
    // eslint-disable-next-line no-control-regex
    if (/[\u0000-\u001f\u007f]/.test(name)) return null;
    if (typeof url !== "string" || url !== url.trim() || /\s/.test(url) || url.length > 2048) return null;
    if (role !== "main" && role !== "mirror") return null;
    let parsed: URL;
    try {
      parsed = new URL(url);
    } catch {
      return null;
    }
    if (parsed.protocol !== "https:" || !parsed.hostname) return null;
    if (parsed.username || parsed.password || parsed.search || parsed.hash) return null;
    if (ids.has(id)) return null;
    const urlKey = normalizedUrlKey(parsed);
    if (urls.has(urlKey)) return null;
    ids.add(id);
    urls.add(urlKey);
    if (role === "main") mains++;
    clean.push({ id, name, url, role });
  }
  if (mains !== 1) return null;

  const publicKey = decodeBase64(OWNER_SERVER_LIST_PUBLIC_KEY_B64);
  const signatureBytes = decodeBase64(signature);
  if (!publicKey || !signatureBytes || signatureBytes.length !== 64) return null;
  const list: SignedServerList = { version, servers: clean, signature };
  if (!verifyEd25519Signature(publicKey, canonicalServerListBytes(list), signatureBytes)) return null;
  return list;
}

/* ------------------------------------------------------------ cache + fetch */

type StorageLike = Pick<Storage, "getItem" | "setItem">;

function defaultStorage(): StorageLike | null {
  try {
    return typeof localStorage === "undefined" ? null : localStorage;
  } catch {
    return null;
  }
}

/**
 * Last good list to start from: the cached list only if it verifies and is newer
 * than the bundled one (an equal-version cache never overrides what shipped with
 * the app); otherwise the bundled fallback. Tampered or rolled-back cache entries
 * are ignored.
 */
export function loadInitialSignedServerList(storage: StorageLike | null = defaultStorage()): SignedServerList {
  try {
    const raw = storage?.getItem(SERVER_LIST_CACHE_KEY);
    if (raw) {
      const cached = validateSignedServerList(JSON.parse(raw) as unknown);
      if (cached && cached.version > BUNDLED_SIGNED_SERVER_LIST.version) return cached;
    }
  } catch {
    // Corrupt cache: fall through to the bundled list.
  }
  return BUNDLED_SIGNED_SERVER_LIST;
}

export function cacheSignedServerList(
  list: SignedServerList,
  storage: StorageLike | null = defaultStorage(),
): void {
  try {
    storage?.setItem(SERVER_LIST_CACHE_KEY, JSON.stringify(list));
  } catch {
    // Storage unavailable/full: the bundled list still covers the next load.
  }
}

/** Fetch and verify one server's list. Null on any network, HTTP or validation failure. */
export async function fetchSignedServerList(
  base: string,
  timeoutMs = 4000,
): Promise<SignedServerList | null> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(`${base.replace(/\/+$/, "")}/v1/server-list`, {
      headers: { accept: "application/json" },
      credentials: "omit",
      cache: "no-store",
      signal: controller.signal,
    });
    if (!res.ok) return null;
    const text = await res.text();
    if (text.length > MAX_LIST_BYTES) return null;
    return validateSignedServerList(JSON.parse(text) as unknown);
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Ask every known server (current list) for its list and return the newest valid
 * one that is strictly newer than `currentVersion`. Older/equal/tampered lists are
 * rejected; if two servers disagree at the same newest version, neither is applied.
 */
export async function fetchNewerSignedServerList(
  bases: string[],
  currentVersion: number,
): Promise<SignedServerList | null> {
  const uniqueBases = [...new Set(bases)];
  const results = await Promise.all(uniqueBases.map((base) => fetchSignedServerList(base)));
  const newer = results.filter(
    (list): list is SignedServerList => list !== null && list.version > currentVersion,
  );
  if (newer.length === 0) return null;
  const newestVersion = Math.max(...newer.map((list) => list.version));
  const newest = newer.filter((list) => list.version === newestVersion);
  const canonical = new TextDecoder().decode(canonicalServerListBytes(newest[0]));
  const conflict = newest.some(
    (list) => new TextDecoder().decode(canonicalServerListBytes(list)) !== canonical,
  );
  return conflict ? null : newest[0];
}
