#!/usr/bin/env bash
set -euo pipefail

kubectl apply -f operator/src/main/resources/crds/restorejury.yaml
kubectl wait --for=condition=Established --timeout=60s crd/restoretrials.restorejury.ahmershah.dev \
  crd/trialruns.restorejury.ahmershah.dev
kubectl create -f operator/src/test/resources/trials.yaml

reject_patch() {
  if kubectl patch "$@" --dry-run=server --type=merge; then
    echo "Invalid resource change was accepted"
    exit 1
  fi
}

reject_patch restoretrial example -p '{"spec":{"source":{"sha256":"invalid"}}}'
reject_patch restoretrial example -p '{"spec":{"engine":"MySQL"}}'
kubectl patch restoretrial example --dry-run=server --type=merge -p '{"spec":{"engine":"MySQL","engineVersion":"8.4"}}'
reject_patch restoretrial example -p '{"spec":{"timeLimitSeconds":0}}'
reject_patch restoretrial example -p '{"spec":{"concurrencyPolicy":"Replace"}}'
kubectl patch restoretrial example --dry-run=server --type=merge -p '{"spec":{"schedule":"0 9 * * *","timeZone":"Asia/Karachi","concurrencyPolicy":"Allow"}}'
reject_patch restoretrial example -p '{"spec":{"checks":[]}}'
reject_patch trialrun example-run -p '{"spec":{"trialGeneration":2}}'
reject_patch trialrun example-run --subresource=status -p '{"status":{"phase":"Unknown"}}'
reject_patch trialrun example-run --subresource=status -p '{"status":{"verdict":"Checking"}}'
kubectl patch trialrun example-run --subresource=status --type=merge -p '{"status":{"phase":"Cleaning","verdict":"Failed","checks":[{"name":"fixture","phase":"Failed","reason":"Mismatch","durationMillis":1}]}}'
test "$(kubectl get trialrun example-run -o jsonpath='{.status.verdict}')" = Failed
kubectl patch trialrun example-run --subresource=status --type=merge -p '{"status":{"phase":"Failed"}}'
test "$(kubectl get trialrun example-run -o jsonpath='{.status.phase}')" = Failed
