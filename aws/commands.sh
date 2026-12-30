#!/usr/bin/env bash
# lambda node22 list 1798608458.9859457
set -uo pipefail

echo "IDENTITY:"; aws sts get-caller-identity --output json 2>&1 | head -20
for R in eu-north-1 us-east-1 eu-west-1 eu-west-2; do
  echo "=== REGION $R ==="
  aws lambda list-functions --region "$R" --function-version ALL \
    --query 'Functions[].{Name:FunctionName,Runtime:Runtime,Version:Version,LastModified:LastModified,Description:Description,MemorySize:MemorySize,Timeout:Timeout,Handler:Handler}' \
    --output json 2>&1 | head -c 8000
  echo
done
