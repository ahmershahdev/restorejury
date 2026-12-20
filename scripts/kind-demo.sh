#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

cluster=restorejury-demo
export KUBECONFIG="$(pwd)/kubeconfig-restorejury-demo"
if kind get clusters | grep -Fxq "$cluster"; then
  echo "The $cluster cluster already exists. See docs/demo.md to access it."
  exit 1
fi
kind create cluster --name "$cluster" --kubeconfig "$KUBECONFIG" \
  --image kindest/node:v1.37.0@sha256:a1ed56cfb0e7b93589bdf97c8cd566405a265939e3620fc4f5de89adff580ae5 --wait 5m
bash scripts/check-chart-install.sh
printf '\nDashboard access: kubectl --kubeconfig %q -n restorejury-system port-forward svc/restorejury-api 8080:8080\n' "$KUBECONFIG"
echo 'Open http://localhost:8080/dashboard and use the read token described in docs/demo.md.'
