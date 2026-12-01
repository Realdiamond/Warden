#!/usr/bin/env bash
# One command to validate the WHOLE Andsv stack before shipping anything.
#
#   ./verify.sh
#
# Runs, and stops at the first failure with a clear banner:
#   1. Typecheck    — shared + worker + services + dashboard
#   2. Build        — the dashboard
#   3. Full E2E     — boots the dev API and drives the real built dashboard (50+ checks)
#   4. Android cfg  — config invariants that a phone-less container CAN catch (the class of bug
#                     that broke chat capture: a missing accessibility flag / permission)
#   5. Android APK  — the child app compiles
#
# What this CANNOT catch: on-device Android behaviour (accessibility reading a live chat, reading
# WhatsApp's on-disk media). Those only surface on a real phone — always smoke-test there too.
set -uo pipefail
cd "$(dirname "$0")"
ROOT="$(pwd)"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
PORT=4100

say()  { printf '\n===== %s =====\n' "$1"; }
pass() { printf '  OK  %s\n' "$1"; }
cleanup() { fuser -k ${PORT}/tcp >/dev/null 2>&1 || true; pkill -f "strip-types.*services/api" >/dev/null 2>&1 || true; }
fail() { printf '\n##########  VERIFY FAILED: %s  ##########\n' "$1"; cleanup; exit 1; }
trap cleanup EXIT

say "1/5 Typecheck (shared + worker + services + dashboard)"
pnpm -C workers/api typecheck            >/tmp/verify_worker.log 2>&1 || fail "worker typecheck — see /tmp/verify_worker.log"; pass "worker"
pnpm -C services/api exec tsc --noEmit    >/tmp/verify_svc.log 2>&1   || fail "services typecheck — see /tmp/verify_svc.log"; pass "services"
pnpm -C web/dashboard exec tsc --noEmit    >/tmp/verify_dash.log 2>&1  || fail "dashboard typecheck — see /tmp/verify_dash.log"; pass "dashboard"

say "2/5 Build dashboard"
pnpm -C web/dashboard build >/tmp/verify_build.log 2>&1 || fail "dashboard build — see /tmp/verify_build.log"; pass "built"

say "3/5 Full E2E (dev API + Playwright)"
cleanup; sleep 1
( cd services/api && PORT=$PORT ANDSV_DB=:memory: ANDSV_JWT_SECRET=testsecret \
    ANDSV_ENCRYPTION_KEY="$(python3 -c "print('a'*64)")" \
    node --experimental-strip-types --experimental-sqlite src/index.ts >/tmp/verify_api.log 2>&1 & )
for _ in $(seq 1 30); do curl -sf "http://localhost:$PORT/health" >/dev/null 2>&1 && break; sleep 0.5; done
curl -sf "http://localhost:$PORT/health" >/dev/null 2>&1 || fail "dev API did not start — see /tmp/verify_api.log"
NODE_PATH=/opt/node-tools/node_modules node web/dashboard/e2e/full.e2e.cjs || fail "full E2E"
cleanup

say "4/5 Android config invariants"
AC="android/child/app/src/main/res/xml/accessibility_service_config.xml"
# These exact flags are what the chat reader needs; dropping flagReportViewIds silently broke chat
# capture entirely. Guard each one.
for need in flagReportViewIds flagRetrieveInteractiveWindows 'canRetrieveWindowContent="true"' 'canPerformGestures="true"'; do
  grep -q -- "$need" "$AC" || fail "accessibility config missing: $need"
done
pass "accessibility flags"
MAN="android/child/app/src/main/AndroidManifest.xml"
for perm in READ_MEDIA_IMAGES READ_MEDIA_AUDIO MANAGE_EXTERNAL_STORAGE RECORD_AUDIO \
            RECEIVE_BOOT_COMPLETED BOOT_COMPLETED MY_PACKAGE_REPLACED FOREGROUND_SERVICE; do
  grep -q -- "$perm" "$MAN" || fail "manifest missing: $perm"
done
pass "manifest permissions/receivers"

say "5/5 Android build (child APK)"
( cd android/child && gradle assembleRelease ) >/tmp/verify_apk.log 2>&1 || fail "android build — see /tmp/verify_apk.log"
pass "APK built"

printf '\n===========================================\n'
printf '  VERIFY OK — whole stack green.\n'
printf '  (Still smoke-test Android capture on a real phone.)\n'
printf '===========================================\n'
