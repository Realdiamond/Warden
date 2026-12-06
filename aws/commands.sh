#!/usr/bin/env bash
aws cloudfront get-distribution --id E7HT5ZP8MNTLO --query 'Distribution.{Domain:DomainName,Status:Status}'
for i in 1 2 3 4 5 6 7 8; do
  echo "attempt $i $(date -u +%H:%M:%S)"
  curl -sS -m 15 -w '\nHTTP:%{http_code}\n' https://d1yiq28wlvp26a.cloudfront.net/health && break || sleep 30
done
