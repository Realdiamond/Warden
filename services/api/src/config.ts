import { randomBytes } from "node:crypto";

// Secrets come from the environment. For local dev we generate ephemeral ones and warn loudly —
// never rely on these in anything a real phone talks to.
const ephemeral: string[] = [];

function secret(name: string): string {
  const v = process.env[name];
  if (v && v.length > 0) return v;
  ephemeral.push(name);
  return randomBytes(32).toString("hex");
}

function encryptionKey(): string {
  const v = process.env.ANDSV_ENCRYPTION_KEY;
  if (v && /^[0-9a-fA-F]{64}$/.test(v)) return v;
  if (v) throw new Error("ANDSV_ENCRYPTION_KEY must be 64 hex characters (32 bytes)");
  ephemeral.push("ANDSV_ENCRYPTION_KEY");
  return randomBytes(32).toString("hex");
}

function encryptionKeyCf(): string | null {
  const v = process.env.ANDSV_ENCRYPTION_KEY_CF;
  if (!v) return null;
  if (/^[0-9a-fA-F]{64}$/.test(v)) return v;
  throw new Error("ANDSV_ENCRYPTION_KEY_CF must be 64 hex characters (32 bytes)");
}

export const config = {
  port: Number(process.env.PORT ?? 4000),
  host: process.env.HOST ?? "0.0.0.0",
  jwtSecret: secret("ANDSV_JWT_SECRET"),
  encryptionKeyHex: encryptionKey(),
  encryptionKeyHexCf: encryptionKeyCf(),
  dbFile: process.env.ANDSV_DB ?? "andsv.db",
};

if (ephemeral.length > 0) {
  console.warn(
    `[andsv] Using EPHEMERAL secrets for: ${ephemeral.join(", ")}. ` +
      `Set these in the environment for anything beyond local dev — otherwise a restart ` +
      `invalidates all tokens and makes stored encrypted data unreadable.`,
  );
}
