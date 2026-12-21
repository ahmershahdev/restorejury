import argparse
import base64
import json
import re
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
BUNDLE = ROOT / "bundle/generated"
REPO = "https://github.com/ahmershahdev/restorejury"


def write_yaml(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(yaml.safe_dump(value, sort_keys=False), encoding="utf-8")


def descriptors(properties):
    return [
        {"path": name, "displayName": re.sub(r"(?<!^)(?=[A-Z])", " ", name).capitalize(),
         "description": field.get("description", name)}
        for name, field in properties.items()
    ]


def owned_crd(crd, resources):
    spec = crd["spec"]
    version = next(version for version in spec["versions"] if version["storage"])
    fields = version["schema"]["openAPIV3Schema"]["properties"]
    names = spec["names"]
    return {
        "name": crd["metadata"]["name"],
        "version": version["name"],
        "kind": names["kind"],
        "displayName": re.sub(r"(?<!^)(?=[A-Z])", " ", names["kind"]),
        "description": {"RestoreTrial": "Backup source, schedule and validation checks",
                        "TrialRun": "One isolated backup restore execution and its verdict"}[names["kind"]],
        "resources": resources,
        "specDescriptors": descriptors(fields["spec"]["properties"]),
        "statusDescriptors": descriptors(fields["status"]["properties"]),
    }


def main():
    parser = argparse.ArgumentParser()
    chart = yaml.safe_load((ROOT / "charts/restorejury/Chart.yaml").read_text(encoding="utf-8"))
    parser.add_argument("--version", default=chart["appVersion"])
    args = parser.parse_args()
    objects = [obj for obj in yaml.safe_load_all(sys.stdin) if obj]
    deployment = next(obj for obj in objects if obj["kind"] == "Deployment")
    image = deployment["spec"]["template"]["spec"]["containers"][0]["image"]
    role = next(obj for obj in objects if obj["kind"] == "Role")
    cluster_rules = [rule for obj in objects if obj["kind"] == "ClusterRole" for rule in obj["rules"]]
    account = deployment["spec"]["template"]["spec"]["serviceAccountName"]
    crds = [obj for obj in objects if obj["kind"] == "CustomResourceDefinition"]
    for crd in crds:
        write_yaml(BUNDLE / "manifests" / (crd["metadata"]["name"] + ".yaml"), crd)
    examples = yaml.safe_load((ROOT / "operator/src/test/resources/trials.yaml").read_text())["items"]
    resources = [
        {"kind": kind, "version": "v1"} for kind in
        ["Namespace", "Pod", "PersistentVolumeClaim", "ResourceQuota", "NetworkPolicy"]
    ]
    icon = base64.b64encode((ROOT / "docs/images/olm-logo.svg").read_bytes()).decode()
    readme = (ROOT / "bundle/README.md").read_text(encoding="utf-8")
    readme = readme.replace(f"restorejury-bundle:{chart['appVersion']}", f"restorejury-bundle:{args.version}")
    readme = readme.replace(f"@refs/tags/v{chart['appVersion']}", f"@refs/tags/v{args.version}")
    (BUNDLE / "README.md").write_text(readme, encoding="utf-8")
    csv = {
        "apiVersion": "operators.coreos.com/v1alpha1",
        "kind": "ClusterServiceVersion",
        "metadata": {
            "name": f"restorejury.v{args.version}",
            "annotations": {
                "alm-examples": json.dumps(examples),
                "capabilities": "Basic Install",
                "categories": "Database, Monitoring",
                "containerImage": image,
                "description": "Scheduled PostgreSQL and MySQL backup restore verification",
                "repository": REPO,
                "support": "RestoreJury",
                "artifacthub.io/category": "database",
                "artifacthub.io/license": "Apache-2.0",
                "artifacthub.io/changes": "- kind: added\n  description: First stable restore verification operator for PostgreSQL and MySQL.\n",
                "artifacthub.io/install": readme.split(
                    "## Install using OLM\n\n", 1)[1].split("\n## Verify the bundle", 1)[0],
                "artifacthub.io/screenshots": yaml.safe_dump([
                    {"title": title, "url": f"{REPO.replace('github.com', 'raw.githubusercontent.com')}/main/docs/images/{name}.png"}
                    for title, name in [("Recovery overview", "recovery-overview"),
                                        ("Run timings and evidence", "run-evidence"),
                                        ("Connect to the evidence API", "connect")]
                ], sort_keys=False),
            },
        },
        "spec": {
            "displayName": "RestoreJury",
            "description": readme,
            "version": args.version,
            "minKubeVersion": "1.30.0",
            "maturity": "stable",
            "provider": {"name": "RestoreJury", "url": "https://restorejury.ahmershah.dev"},
            "maintainers": [{"name": "RestoreJury"}],
            "links": [{"name": "Documentation", "url": REPO}],
            "keywords": ["backup", "recovery", "postgresql", "mysql"],
            "icon": [{"base64data": icon, "mediatype": "image/svg+xml"}],
            "installModes": [{"type": mode, "supported": mode == "OwnNamespace"} for mode in
                             ["OwnNamespace", "SingleNamespace", "MultiNamespace", "AllNamespaces"]],
            "install": {
                "strategy": "deployment",
                "spec": {
                    "permissions": [{"serviceAccountName": account, "rules": role["rules"]}],
                    "clusterPermissions": [{"serviceAccountName": account, "rules": cluster_rules}],
                    "deployments": [{"name": deployment["metadata"]["name"], "spec": deployment["spec"]}],
                },
            },
            "customresourcedefinitions": {"owned": [owned_crd(crd, resources) for crd in crds]},
            "relatedImages": [{"name": "operator", "image": image}],
        },
    }
    if args.version == "1.0.1":
        annotations = csv["metadata"]["annotations"]
        annotations["artifacthub.io/containsSecurityUpdates"] = "true"
        annotations["artifacthub.io/changes"] = (
            "- kind: security\n  description: Replace the Ubuntu runtime with a scanned Wolfi Java 21 runtime.\n"
        )
    write_yaml(BUNDLE / "manifests/restorejury.clusterserviceversion.yaml", csv)
    write_yaml(BUNDLE / "metadata/annotations.yaml", {"annotations": {
        "operators.operatorframework.io.bundle.mediatype.v1": "registry+v1",
        "operators.operatorframework.io.bundle.manifests.v1": "manifests/",
        "operators.operatorframework.io.bundle.metadata.v1": "metadata/",
        "operators.operatorframework.io.bundle.package.v1": "restorejury",
        "operators.operatorframework.io.bundle.channels.v1": "stable",
        "operators.operatorframework.io.bundle.channel.default.v1": "stable",
    }})
    tests = ["basic-check-spec", "olm-bundle-validation", "olm-crds-have-validation",
             "olm-crds-have-resources", "olm-spec-descriptors", "olm-status-descriptors"]
    write_yaml(BUNDLE / "tests/scorecard/config.yaml", {
        "apiVersion": "scorecard.operatorframework.io/v1alpha3",
        "kind": "Configuration",
        "metadata": {"name": "config"},
        "stages": [{"parallel": True, "tests": [
            {"image": "quay.io/operator-framework/scorecard-test:v1.42.3@sha256:2370b520e3ca95b25544191d618b8b7fbe5a7c438ed84f729351847aee0ca6ea",
             "entrypoint": ["scorecard-test", test],
             "labels": {"suite": "basic" if test.startswith("basic") else "olm", "test": test + "-test"}}
            for test in tests
        ]}],
    })


if __name__ == "__main__":
    main()
