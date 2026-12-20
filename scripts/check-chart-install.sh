#!/usr/bin/env bash
set -euo pipefail
namespace=restorejury-system
fixture=restorejury-fixture
release=restorejury
db_password=$(openssl rand -hex 24)
ingest_token=$(openssl rand -hex 32)
read_token=$(openssl rand -hex 32)
sql='CREATE TABLE accounts (id integer PRIMARY KEY); INSERT INTO accounts VALUES (1);'
checksum=$(printf '%s' "$sql" | sha256sum | cut -d' ' -f1)

kubectl create namespace "$namespace"
kubectl label namespace "$namespace" pod-security.kubernetes.io/enforce=restricted
kubectl create namespace "$fixture"
kubectl -n "$fixture" run evidence-db --image=postgres:18-bookworm --env="POSTGRES_PASSWORD=$db_password" --port=5432
kubectl -n "$fixture" expose pod evidence-db --port=5432
kubectl -n "$fixture" create configmap backup --from-literal=accounts.sql="$sql"
kubectl -n "$fixture" apply -f - <<YAML
apiVersion: v1
kind: Pod
metadata:
  name: backup
  labels:
    app: backup
spec:
  containers:
    - name: http
      image: busybox:1.37.0
      command: [httpd, -f, -p, "8080", -h, /fixture]
      ports:
        - containerPort: 8080
      volumeMounts:
        - name: backup
          mountPath: /fixture/backups
  volumes:
    - name: backup
      configMap:
        name: backup
---
apiVersion: v1
kind: Service
metadata:
  name: backup
spec:
  selector:
    app: backup
  ports:
    - port: 8080
YAML
kubectl -n "$fixture" wait --for=condition=Ready pod/backup pod/evidence-db --timeout=180s
kubectl -n "$namespace" create secret generic fixture-reader --from-literal=AWS_ACCESS_KEY_ID=fixture --from-literal=AWS_SECRET_ACCESS_KEY=fixture
kubectl -n "$namespace" create secret generic evidence-config \
  --from-literal=SPRING_DATASOURCE_URL="jdbc:postgresql://evidence-db.$fixture.svc:5432/postgres" \
  --from-literal=SPRING_DATASOURCE_USERNAME=postgres \
  --from-literal=SPRING_DATASOURCE_PASSWORD="$db_password" \
  --from-literal=RESTOREJURY_INGEST_TOKEN="$ingest_token" \
  --from-literal=RESTOREJURY_READ_TOKEN="$read_token"
"$HELM" upgrade --install "$release" charts/restorejury --namespace "$namespace" \
  --set api.existingSecret=evidence-config \
  --set 'operator.backupSecretNames[0]=fixture-reader' \
  --set operator.image=restorejury-operator:ci --set api.image=restorejury-api:ci --wait --timeout 5m

identity="system:serviceaccount:$namespace:$release-operator"
test "$(kubectl auth can-i get secret/fixture-reader -n "$namespace" --as="$identity")" = yes
test "$(kubectl auth can-i list secrets -n "$namespace" --as="$identity")" = no
test "$(kubectl auth can-i get secret/evidence-config -n "$namespace" --as="$identity")" = no
test "$(kubectl auth can-i create pods/unrelated --subresource=exec -n "$fixture" --as="$identity")" = no
test "$(kubectl auth can-i create pods/postgres --subresource=exec -n "$fixture" --as="$identity")" = yes
if kubectl --as="$identity" create namespace restorejury-forbidden --dry-run=server; then
  echo "Workspace admission allowed an unrelated namespace"
  exit 1
fi
if kubectl --as="$identity" -n "$fixture" run postgres --image=postgres:18-bookworm --dry-run=server; then
  echo "Workspace admission allowed a pod outside a run"
  exit 1
fi
test "$(kubectl auth can-i get pods --as="system:serviceaccount:$namespace:$release-api" -n "$namespace")" = no
kubectl -n "$namespace" apply -f - <<YAML
apiVersion: restorejury.ahmershah.dev/v1alpha1
kind: RestoreTrial
metadata:
  name: fixture
spec:
  source:
    bucket: backups
    key: accounts.sql
    sha256: $checksum
    region: us-east-1
    endpoint: http://backup.$fixture.svc:8080
    credentialSecret: fixture-reader
  engine: PostgreSQL
  engineVersion: '18'
  checks:
    - name: accounts
      query: SELECT count(*) FROM accounts
      expected: '1'
  timeLimitSeconds: 300
YAML
kubectl -n "$namespace" wait --for=jsonpath='{.status.lastPhase}'=Passed restoretrial/fixture --timeout=360s
run=$(kubectl -n "$namespace" get restoretrial fixture -o jsonpath='{.status.lastRunName}')
uid=$(kubectl -n "$namespace" get trialrun "$run" -o jsonpath='{.metadata.uid}')
test "$(kubectl -n "$namespace" get trialrun "$run" -o jsonpath='{.status.verdict}')" = Passed
test -z "$(kubectl get namespace "restorejury-$uid" --ignore-not-found -o name)"
kubectl -n "$namespace" port-forward "svc/$release-api" 18080:8080 > /dev/null 2>&1 &
forward=$!
trap 'kill "$forward" 2>/dev/null || true' EXIT
for attempt in {1..20}; do
  if curl --silent --fail --output /dev/null http://127.0.0.1:18080/actuator/health; then break; fi
  sleep 2
done
curl --fail --silent --show-error --header "Authorization: Bearer $read_token" "http://127.0.0.1:18080/api/v1/runs/$uid" | python -c 'import json,sys; assert json.load(sys.stdin)["verdict"] == "Passed"'
echo 'Installed chart restored the backup, published evidence and cleaned up the workspace'
