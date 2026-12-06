// Owner-signed server list: the ONLY way servers enter the pipeline.
//
// The owner (not a parent, not a dashboard) signs the list of servers with an
// Ed25519 private key that lives outside this repo. Every client bundles the
// public key below and only trusts a list whose signature verifies against it.
// Parents cannot add/remove servers; the old parent-managed mirrorDestinations
// field is legacy and ignored by the servers.
//
// Canonical signed bytes: JSON.stringify({ version, servers }) where each
// server object has keys id, name, url, role in exactly that order. The
// signature is Ed25519 over the UTF-8 bytes of that string, base64-encoded.

export type ServerRole = "main" | "mirror";

export interface SignedServer {
  id: string;
  name: string;
  url: string; // https origin, no trailing slash, no credentials/query/fragment
  role: ServerRole;
}

export interface SignedServerList {
  version: number; // positive integer, bumped monotonically by the owner tool
  servers: SignedServer[];
  signature: string; // base64 Ed25519 signature over the canonical bytes
}

/** Raw 32-byte Ed25519 public key, base64. The private key is never in the repo. */
export const OWNER_ED25519_PUBLIC_KEY_BASE64 = "DpacGyBxsOx53VzEUJQjgpV6/rY7m32BLTGfpqx+s1Q=";

/** Bundled v1 list, signed by the owner. Servers may override via ANDSV_SERVER_LIST_JSON. */
export const BUNDLED_SIGNED_SERVER_LIST: SignedServerList = {
  version: 1,
  servers: [
    { id: "cloudflare", name: "Cloudflare (main)", url: "https://andsv-api.homegoing.workers.dev", role: "main" },
    { id: "aws", name: "AWS (mirror)", url: "https://d1yiq28wlvp26a.cloudfront.net", role: "mirror" },
  ],
  signature: "QOyIPAPJB6yH9eM6u/N90rqxeojggAvHAu0UBkkLv/hISCD2gVKnFE8vM1L3/8h3BUINJyQYHIRB59+ADqonAQ==",
};

/** An enrollment code (main -> mirror auto-pairing) is valid for 15 minutes, single use. */
export const ENROLLMENT_CODE_TTL_MS = 15 * 60 * 1000;

const ID_RE = /^[a-z0-9][a-z0-9_-]{0,63}$/;
const BASE64_RE = /^[A-Za-z0-9+/]+={0,2}$/;

function base64DecodedLength(s: string): number {
  if (!BASE64_RE.test(s) || s.length % 4 !== 0) return -1;
  const padding = s.endsWith("==") ? 2 : s.endsWith("=") ? 1 : 0;
  return (s.length / 4) * 3 - padding;
}

/**
 * Structural validation of a signed server list (does NOT verify the signature;
 * use verifySignedServerList for that). Returns a list of problems, empty = valid.
 * Rules: positive-integer version, 1..10 servers, unique ids, unique urls,
 * https-only urls with no credentials/query/fragment/trailing slash, exactly
 * one main, and a 64-byte base64 signature.
 */
export function validateSignedServerList(raw: unknown): string[] {
  const errors: string[] = [];
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return ["not an object"];
  const o = raw as Record<string, unknown>;

  if (typeof o.version !== "number" || !Number.isInteger(o.version) || o.version < 1) {
    errors.push("version must be a positive integer");
  }
  if (typeof o.signature !== "string" || base64DecodedLength(o.signature) !== 64) {
    errors.push("signature must be base64 for a 64-byte Ed25519 signature");
  }
  if (!Array.isArray(o.servers) || o.servers.length < 1 || o.servers.length > 10) {
    errors.push("servers must be an array of 1..10 entries");
    return errors;
  }

  const ids = new Set<string>();
  const urls = new Set<string>();
  let mains = 0;
  for (const [i, item] of o.servers.entries()) {
    if (!item || typeof item !== "object" || Array.isArray(item)) {
      errors.push(`servers[${i}] is not an object`);
      continue;
    }
    const s = item as Record<string, unknown>;
    if (typeof s.id !== "string" || !ID_RE.test(s.id)) {
      errors.push(`servers[${i}].id must match ${ID_RE}`);
    } else if (ids.has(s.id)) {
      errors.push(`duplicate server id: ${s.id}`);
    } else {
      ids.add(s.id);
    }
    if (typeof s.name !== "string" || !s.name.trim() || s.name.length > 80) {
      errors.push(`servers[${i}].name must be 1..80 characters`);
    }
    if (s.role !== "main" && s.role !== "mirror") {
      errors.push(`servers[${i}].role must be "main" or "mirror"`);
    } else if (s.role === "main") {
      mains += 1;
    }
    if (typeof s.url !== "string" || s.url !== s.url.trim() || s.url.endsWith("/")) {
      errors.push(`servers[${i}].url must be an https origin with no trailing slash`);
      continue;
    }
    let parsed: URL;
    try {
      parsed = new URL(s.url);
    } catch {
      errors.push(`servers[${i}].url is not a valid URL`);
      continue;
    }
    if (
      parsed.protocol !== "https:" ||
      parsed.username ||
      parsed.password ||
      parsed.search ||
      parsed.hash ||
      (parsed.pathname !== "/" && parsed.pathname !== "")
    ) {
      errors.push(`servers[${i}].url must be https with no credentials, path, query, or fragment`);
      continue;
    }
    // Compare on the normalized origin so case/port spellings cannot duplicate a server.
    if (urls.has(parsed.origin)) {
      errors.push(`duplicate server url: ${s.url}`);
    } else {
      urls.add(parsed.origin);
    }
  }
  if (mains !== 1) errors.push(`exactly one server must have role "main" (found ${mains})`);
  return errors;
}

/** Parse + structurally validate; returns a normalized copy or null. */
export function parseSignedServerList(raw: unknown): SignedServerList | null {
  let v: unknown = raw;
  if (typeof raw === "string") {
    try {
      v = JSON.parse(raw);
    } catch {
      return null;
    }
  }
  if (validateSignedServerList(v).length > 0) return null;
  const o = v as SignedServerList;
  return {
    version: o.version,
    servers: o.servers.map((s) => ({ id: s.id, name: s.name, url: s.url, role: s.role })),
    signature: o.signature,
  };
}

/**
 * The list a server should serve/trust: the ANDSV_SERVER_LIST_JSON env override
 * when it is structurally valid, otherwise the bundled list. The override is
 * operator-controlled config and must be owner-signed JSON from
 * tools/owner-server-list.mjs; clients verify the signature and reject a bad
 * list, so a typo here cannot redirect phones to an unsigned server.
 */
export function resolveSignedServerList(envJson?: string | null): SignedServerList {
  return parseSignedServerList(envJson ?? null) ?? BUNDLED_SIGNED_SERVER_LIST;
}

/** Canonical JSON string that the owner signature covers. Key order is fixed. */
export function canonicalServerListJson(list: { version: number; servers: SignedServer[] }): string {
  return JSON.stringify({
    version: list.version,
    servers: list.servers.map((s) => ({ id: s.id, name: s.name, url: s.url, role: s.role })),
  });
}

export function canonicalServerListBytes(list: { version: number; servers: SignedServer[] }): Uint8Array {
  return new TextEncoder().encode(canonicalServerListJson(list));
}

/** The single main server in a valid list. */
export function mainServer(list: SignedServerList): SignedServer {
  return list.servers.find((s) => s.role === "main") ?? list.servers[0]!;
}

/** Exact-url lookup (enrollment mainUrl must match a signed url character for character). */
export function findServerByUrl(list: SignedServerList, url: string): SignedServer | null {
  return list.servers.find((s) => s.url === url) ?? null;
}

function base64ToBytes(s: string): Uint8Array {
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  const clean = s.replace(/=+$/, "");
  const out: number[] = [];
  let bits = 0;
  let value = 0;
  for (const ch of clean) {
    const idx = alphabet.indexOf(ch);
    if (idx < 0) throw new Error("invalid base64");
    value = (value << 6) | idx;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out.push((value >> bits) & 0xff);
    }
  }
  return new Uint8Array(out);
}

interface SubtleLike {
  importKey(format: string, keyData: Uint8Array, algorithm: { name: string }, extractable: boolean, usages: string[]): Promise<unknown>;
  verify(algorithm: { name: string }, key: unknown, signature: Uint8Array, data: Uint8Array): Promise<boolean>;
}

/**
 * Verify the owner signature with Web Crypto Ed25519 (Node 20+, Cloudflare
 * Workers, modern browsers). Returns false — never throws — when Web Crypto
 * Ed25519 is unavailable or anything about the list is off.
 */
export async function verifySignedServerList(
  list: SignedServerList,
  publicKeyBase64: string = OWNER_ED25519_PUBLIC_KEY_BASE64,
): Promise<boolean> {
  try {
    if (validateSignedServerList(list).length > 0) return false;
    const subtle = (globalThis as { crypto?: { subtle?: SubtleLike } }).crypto?.subtle;
    if (!subtle) return false;
    const key = await subtle.importKey("raw", base64ToBytes(publicKeyBase64), { name: "Ed25519" }, false, ["verify"]);
    return await subtle.verify(
      { name: "Ed25519" },
      key,
      base64ToBytes(list.signature),
      canonicalServerListBytes(list),
    );
  } catch {
    return false;
  }
}
