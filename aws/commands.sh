#!/usr/bin/env bash
# Public verification of live /cld page (no SSM, no EC2 changes)
# run: 1797005468.419
set -euo pipefail
curl -sf -o /tmp/cld.html -w "cld_http=%{http_code}\n" https://d1yiq28wlvp26a.cloudfront.net/cld
echo "copy_done_count=$(grep -c 'Copy is done' /tmp/cld.html)"
echo "backup_count=$(grep -c '55,273' /tmp/cld.html)"
echo "signing_in_count=$(grep -c 'Signing in, please wait' /tmp/cld.html)"
echo "stale_count=$(grep -c 'still running' /tmp/cld.html || echo 0)"
curl -sf -w "health_http=%{http_code}\n" https://d1yiq28wlvp26a.cloudfront.net/health
