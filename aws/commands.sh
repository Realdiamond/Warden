#!/usr/bin/env bash
aws cloudfront list-distributions --query 'DistributionList.Items[].{Id:Id,Domain:DomainName}' 2>&1 || true
