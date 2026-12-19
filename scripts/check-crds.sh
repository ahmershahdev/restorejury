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
reject_patch restoretrial example -p '{"spec":{"timeLimitSeconds":0}}'
reject_patch restoretrial example -p '{"spec":{"checks":[]}}'
reject_patch trialrun example-run -p '{"spec":{"trialGeneration":2}}'
reject_patch trialrun example-run --subresource=status -p '{"status":{"phase":"Unknown"}}'
kubectl patch trialrun example-run --subresource=status --type=merge -p '{"status":{"phase":"Failed"}}'
test "$(kubectl get trialrun example-run -o jsonpath='{.status.phase}')" = Failed
