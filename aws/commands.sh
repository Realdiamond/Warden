#!/usr/bin/env bash
# Runner-side S3 check (read-only, no SSM)
# run: 1796996136.460116
set -uo pipefail
echo "RUNNER_S3_CHECK {"
aws sts get-caller-identity --region eu-north-1 2>&1
aws s3api head-object --bucket andsv-backup-469465348824 --key andsv-export-2026-12-11.sql --region eu-north-1 2>&1
echo "--- ls ---"
aws s3 ls s3://andsv-backup-469465348824/ --region eu-north-1 2>&1
echo "} RUNNER_S3_CHECK"
