#!/usr/bin/env bash
set -euo pipefail
EXISTING=$(aws cloudfront list-distributions --query "DistributionList.Items[?Comment=='andsv-backup'].{Id:Id,Domain:DomainName,Status:Status}" --output json)
echo "existing: $EXISTING"
if [ "$EXISTING" != "[]" ] && [ "$EXISTING" != "null" ] && [ -n "$EXISTING" ]; then exit 0; fi
DNS=$(aws ec2 describe-instances --region eu-north-1 --instance-ids i-08b3690e102705963 --query 'Reservations[0].Instances[0].PublicDnsName' --output text)
echo "origin dns: $DNS"
cat > /tmp/dist.json <<JSON
{
  "CallerReference": "andsv-backup-1",
  "Comment": "andsv-backup",
  "Enabled": true,
  "Origins": {"Quantity": 1, "Items": [{
    "Id": "andsv-ec2",
    "DomainName": "$DNS",
    "CustomOriginConfig": {"HTTPPort": 4000, "HTTPSPort": 443, "OriginProtocolPolicy": "http-only", "OriginSslProtocols": {"Quantity": 1, "Items": ["TLSv1.2"]}}
  }]},
  "DefaultCacheBehavior": {
    "TargetOriginId": "andsv-ec2",
    "ViewerProtocolPolicy": "redirect-to-https",
    "AllowedMethods": {"Quantity": 7, "Items": ["GET","HEAD","OPTIONS","PUT","POST","PATCH","DELETE"], "CachedMethods": {"Quantity": 2, "Items": ["GET","HEAD"]}},
    "ForwardedValues": {"QueryString": true, "Cookies": {"Forward": "all"}, "Headers": {"Quantity": 1, "Items": ["*"]}},
    "MinTTL": 0, "DefaultTTL": 0, "MaxTTL": 0,
    "Compress": true
  },
  "PriceClass": "PriceClass_100",
  "ViewerCertificate": {"CloudFrontDefaultCertificate": true}
}
JSON
aws cloudfront create-distribution --distribution-config file:///tmp/dist.json \
  --query 'Distribution.{Id:Id,Domain:DomainName,Status:Status}'
