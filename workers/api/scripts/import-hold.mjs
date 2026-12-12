// Driver for the R2 hold import (2026-12-12).
// Held phone-upload batches live in R2 under hold/<device-id>/ until D1
// writes are available again. Run AFTER the 01:00 UTC reset:
//   node scripts/import-hold.mjs --device <id> --token <account-token>
//   node scripts/import-hold.mjs --device <id> --token <account-token> --list
//   node scripts/import-hold.mjs --device <id> --token <account-token> --delete --limit 100
// --list only shows what is held. Without --delete, held files are KEPT
// as the backup after import. The account token comes from argv or the
// ANDSV_ACCOUNT_TOKEN env var; it is never written anywhere by this script.
const args = process.argv.slice(2);
const get = (name) => {
  const i = args.indexOf(name);
  return i >= 0 && args[i + 1] ? args[i + 1] : undefined;
};
const base = (get("--base") ?? "https://andsv-api.homegoing.workers.dev").replace(/\/+$/, "");
const deviceId = get("--device");
const token = get("--token") ?? process.env.ANDSV_ACCOUNT_TOKEN;
const limit = get("--limit") ?? "100";
const del = args.includes("--delete");
const listOnly = args.includes("--list");
if (!deviceId || !token) {
  console.error("usage: node scripts/import-hold.mjs --device <id> --token <account-token> [--list] [--delete] [--limit N] [--base URL]");
  process.exit(2);
}
const headers = { authorization: `Bearer ${token}` };
if (listOnly) {
  const res = await fetch(`${base}/v1/devices/${deviceId}/hold`, { headers });
  const body = await res.text();
  console.log(res.status, body);
  process.exit(res.ok ? 0 : 1);
}
const url = `${base}/v1/devices/${deviceId}/hold/import?limit=${encodeURIComponent(limit)}${del ? "&delete=1" : ""}`;
const res = await fetch(url, { method: "POST", headers });
console.log(res.status, await res.text());
process.exit(res.ok ? 0 : 1);
