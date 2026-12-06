#!/usr/bin/env bash
set -euo pipefail
API=https://d1yiq28wlvp26a.cloudfront.net
EMAIL="sync-test-$(date +%s)@example.com"
PASS="SyncTest-$(openssl rand -hex 8)"
echo "== signup =="
SIGNUP=$(curl -sS -X POST "$API/v1/auth/signup" -H 'content-type: application/json' -d "{\"email\":\"$EMAIL\",\"password\":\"$PASS\"}")
echo "$SIGNUP" | head -c 200; echo
TOKEN=$(echo "$SIGNUP" | python3 -c 'import sys,json; print(json.load(sys.stdin).get("token",""))')
echo "== create device =="
DEV=$(curl -sS -X POST "$API/v1/devices" -H "authorization: Bearer $TOKEN" -H 'content-type: application/json' -d '{"name":"AWS sync test"}')
echo "$DEV" | head -c 300; echo
echo "== s3 roundtrip =="
echo "andsv-sync-test $(date -u +%FT%TZ)" > /tmp/sync.txt
aws s3 cp /tmp/sync.txt s3://andsv-backup-469465348824/sync-test.txt --region eu-north-1
aws s3 cp s3://andsv-backup-469465348824/sync-test.txt - --region eu-north-1
echo "== health =="
curl -sS -w '\nHTTP:%{http_code}\n' "$API/health"
