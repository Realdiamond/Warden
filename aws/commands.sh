#!/usr/bin/env bash
# Runner-side S3 bucket listing for nightly backup check (read-only)
# run: 1797066725.2316573
set -uo pipefail
echo "RUNNER_S3_LS {{"
aws sts get-caller-identity --region eu-north-1 2>&1
aws s3 ls s3://andsv-backup-469465348824/ --region eu-north-1 --human-readable 2>&1
echo "--- size ---"
aws s3api list-objects-v2 --bucket andsv-backup-469465348824 --region eu-north-1 --query 'Contents[].{Key:Key,Size:Size,LastModified:LastModified}' --output json 2>&1
echo "}} RUNNER_S3_LS"
