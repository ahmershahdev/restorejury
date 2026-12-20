#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

stack="restorejury-load-$$"
fixture=$(mktemp -d)
export TEST_PASSWORD=$(openssl rand -hex 24)
export TEST_CLIENT_SECRET=$(openssl rand -hex 32)
export TEST_INGEST_TOKEN=$(openssl rand -hex 32)
export TEST_READ_TOKEN=$(openssl rand -hex 32)
db_password=$(openssl rand -hex 24)
api_image="${RESTOREJURY_API_IMAGE:-restorejury-api:ci}"
test_image="$stack-browser"

cleanup() {
  status=$?
  if [[ "$status" != 0 ]]; then
    docker logs "$stack-api" --tail 100 || true
    docker logs "$stack-idp" --tail 40 || true
  fi
  docker rm -f "$stack-api" "$stack-idp" "$stack-db" >/dev/null 2>&1 || true
  docker network rm "$stack" >/dev/null 2>&1 || true
  docker image rm "$test_image" >/dev/null 2>&1 || true
  rm -f -- "$fixture/restorejury-realm.json"
  rmdir -- "$fixture"
}
trap cleanup EXIT

"${PYTHON:-python3}" - "$fixture/restorejury-realm.json" <<'PY'
import json
import os
import sys

groups = ["restorejury-viewer", "restorejury-operator"]
realm = {
    "realm": "restorejury", "enabled": True, "sslRequired": "none",
    "groups": [{"name": group} for group in groups],
    "users": [
        {"username": f"user-{index}", "enabled": True,
         "firstName": "Fixture", "lastName": f"User {index}",
         "email": f"user-{index}@example.invalid", "emailVerified": True,
         "groups": ["/" + groups[int(index >= 3)]],
         "credentials": [{"type": "password", "value": os.environ["TEST_PASSWORD"], "temporary": False}]}
        for index in range(5)
    ],
    "clients": [{
        "clientId": "restorejury", "enabled": True, "publicClient": False,
        "secret": os.environ["TEST_CLIENT_SECRET"], "protocol": "openid-connect",
        "standardFlowEnabled": True, "redirectUris": ["http://api:8080/login/oauth2/code/restorejury"],
        "protocolMappers": [{
            "name": "groups", "protocol": "openid-connect", "protocolMapper": "oidc-group-membership-mapper",
            "config": {"claim.name": "groups", "full.path": "false", "id.token.claim": "true"}
        }]
    }]
}
with open(sys.argv[1], "w", encoding="utf-8") as stream:
    json.dump(realm, stream)
PY

docker build -f web/Dockerfile.e2e -t "$test_image" web
docker network create "$stack"
docker run -d --name "$stack-db" --network "$stack" --network-alias db \
  -e "POSTGRES_PASSWORD=$db_password" postgres:18-bookworm
realm_file="$fixture/restorejury-realm.json"
if command -v cygpath >/dev/null; then
  realm_file=$(cygpath -m "$realm_file")
  export MSYS_NO_PATHCONV=1
fi
docker run -d --name "$stack-idp" --network "$stack" --network-alias idp --memory 1536m \
  --mount "type=bind,src=$realm_file,dst=/opt/keycloak/data/import/restorejury-realm.json,readonly" \
  quay.io/keycloak/keycloak:26.8.3 start-dev --import-realm --hostname=http://idp:8080

wait_for() {
  docker run --rm --network "$stack" "$test_image" node -e '
    (async () => {
      const deadline = Date.now() + 120000;
      while (Date.now() < deadline) {
        try { if ((await fetch(process.argv[1], {signal: AbortSignal.timeout(3000)})).ok) return; } catch {}
        await new Promise(resolve => setTimeout(resolve, 1000));
      }
      throw new Error("Service did not become ready: " + process.argv[1]);
    })().catch(error => { console.error(error.message); process.exit(1); })
  ' "$1"
}
wait_for http://idp:8080/realms/restorejury/.well-known/openid-configuration
docker run -d --name "$stack-api" --network "$stack" --network-alias api --memory 1g \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/postgres \
  -e SPRING_DATASOURCE_USERNAME=postgres -e "SPRING_DATASOURCE_PASSWORD=$db_password" \
  -e "RESTOREJURY_INGEST_TOKEN=$TEST_INGEST_TOKEN" -e "RESTOREJURY_READ_TOKEN=$TEST_READ_TOKEN" \
  -e RESTOREJURY_COOKIE_SECURE=false \
  -e SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_RESTOREJURY_CLIENTID=restorejury \
  -e "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_RESTOREJURY_CLIENTSECRET=$TEST_CLIENT_SECRET" \
  -e SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_RESTOREJURY_SCOPE=openid,profile \
  -e SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_RESTOREJURY_ISSUERURI=http://idp:8080/realms/restorejury \
  "$api_image"
wait_for http://api:8080/actuator/health

docker run --rm --network "$stack" --ipc=host \
  -e TEST_PASSWORD -e TEST_INGEST_TOKEN -e TEST_READ_TOKEN "$test_image"

docker restart "$stack-api"
wait_for http://api:8080/actuator/health
docker run --rm --network "$stack" -e TEST_READ_TOKEN "$test_image" node -e '
  (async () => {
    const headers = {Authorization: "Bearer " + process.env.TEST_READ_TOKEN};
    const url = "http://api:8080/api/v1/runs?limit=100";
    const first = await fetch(url, {headers});
    if (!first.ok) throw new Error("Cannot read evidence after restart");
    const page = await first.json();
    const second = await fetch(url + "&cursor=" + encodeURIComponent(page.nextCursor), {headers});
    if (!second.ok) throw new Error("Cannot read the next evidence page");
    const ids = new Set([...page.items, ...(await second.json()).items].map(run => run.id));
    if (ids.size !== 154) throw new Error("Evidence missing after API restart");
    console.log("All 154 evidence records survived API container restart");
  })().catch(error => {console.error(error.message); process.exit(1);})
'
