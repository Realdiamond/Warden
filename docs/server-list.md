# Owner-signed server list + auto-enrollment

Servers enter the pipeline only through a list signed by the owner with an
Ed25519 private key that lives outside this repo. Parents cannot add or remove
servers: `mirrorDestinations` writes are ignored and always returned as `[]`
(the DB column and type remain for backward compatibility only).

## Signed list

```json
{"version":1,"servers":[{"id":"cloudflare","name":"Cloudflare (main)","url":"https://andsv-api.homegoing.workers.dev","role":"main"},{"id":"aws","name":"AWS (mirror)","url":"https://d1yiq28wlvp26a.cloudfront.net","role":"mirror"}],"signature":"<base64>"}
```

- Canonical signed bytes: `JSON.stringify({version, servers})` with server
  keys `id,name,url,role` in that order; Ed25519 over the UTF-8 bytes.
- Validation (shared, `packages/shared/src/server-list.ts`): positive-integer
  version, https-only origin urls (no trailing slash/path/query/credentials),
  unique ids and urls, exactly one `main`, 64-byte base64 signature.
- Clients bundle the owner public key (`OWNER_ED25519_PUBLIC_KEY_BASE64`) and
  the v1 list, fetch `GET /v1/server-list` (no auth, `Cache-Control: public,
  max-age=300`), verify the signature, and only accept a higher version.
- Servers serve the bundled list unless `ANDSV_SERVER_LIST_JSON` is set to a
  structurally valid owner-signed list (operator config; clients still verify
  the signature, so a bad value cannot redirect phones). On the Worker this
  endpoint bypasses the D1 read-budget guard entirely.

## Auto-enrollment (phone pairs itself to a mirror)

1. Phone is paired on main. It calls `POST /v1/enrollment-codes` on main with
   its device token → `{code, expiresAt}`. The code is 256-bit random, stored
   only as a hash, bound to device + account email + device name + consent,
   single-use, 15-minute expiry. Issuing a new code supersedes unused ones.
2. Phone calls `POST /v1/enroll {code, mainUrl, deviceName?, platform?,
   appVersion?}` on the mirror. `mainUrl` must exactly match a server in the signed list (the code issuer:
   main normally, the old main after a role swap) — signed URLs are the only
   callback targets (no phone-supplied SSRF target).
3. Mirror peeks: `POST {mainUrl}/v1/enrollment-codes/verify {code, peek:true}`
   → `{email, deviceName, consentAcceptedAt}` without consuming. If the mirror
   has no account for that email it returns `409 {error:"account_required"}`
   and the code stays usable after the parent signs up there.
4. Mirror consumes (`peek` omitted; atomic single-use), creates a paired
   device row under the matching account with the consent timestamp from
   main, and returns `{deviceId, deviceToken}`. Each successful enroll creates
   a new device row; the single-use code prevents duplicates from retries
   after success (a retry gets `410`).

Errors: `401 invalid_enrollment_code`, `410 enrollment_code_used` /
`enrollment_code_expired`, `400 invalid_main_url`, `502 main_unreachable` /
`main_verify_failed`.

`ANDSV_ENROLL_MAIN_OVERRIDE` replaces the callback base URL for tests/local
development only (e.g. `http://127.0.0.1:<port>`). Never set it in production.

## Owner tool

```sh
node tools/owner-server-list.mjs show
ANDSV_OWNER_KEY=/path/to/owner-private-key.pem \
  node tools/owner-server-list.mjs add --id aws2 --name "AWS 2 (mirror)" \
    --url https://example.cloudfront.net --role mirror
node tools/owner-server-list.mjs remove --id aws2     # refuses to remove main
node tools/owner-server-list.mjs set-main --id aws
node tools/owner-server-list.mjs sign                  # sign an unsigned draft
```

Mutations bump `version` monotonically, validate https/one-main (warns outside
2–3 servers), sign when a key is available (`--key` or `$ANDSV_OWNER_KEY`),
and print rollout instructions: set `ANDSV_SERVER_LIST_JSON` on every server
and/or commit the list as the bundled constant in
`packages/shared/src/server-list.ts` (plus the Android bundled copy). The
private key must never be committed.
