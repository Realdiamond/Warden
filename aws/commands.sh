#!/usr/bin/env bash
for r in us-east-1 us-east-2 us-west-1 us-west-2 ca-central-1 eu-west-1 eu-central-1 ap-south-1 ap-southeast-2 ap-northeast-1 sa-east-1; do
  if aws ec2 describe-instances --region "$r" --query 'Reservations[].Instances[].InstanceId' --output text >/dev/null 2>&1; then
    echo "ALLOWED $r"
  else
    echo "denied $r"
  fi
done
aws freetier get-account-plan-state --region us-east-1 || true
