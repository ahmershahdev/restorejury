import argparse
import base64
import json
import re
import subprocess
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
    parser.add_argument("--helm", default="helm")
    parser.add_argument("--version", default="0.1.0")
    parser.add_argument("--image", default="ghcr.io/ahmershahdev/restorejury-operator:0.1.0-SNAPSHOT")
    args = parser.parse_args()
    rendered = subprocess.check_output([
        args.helm, "template", "restorejury", str(ROOT / "charts/restorejury"),
        "--set", "api.enabled=false", "--set", f"operator.image={args.image}", "--include-crds"
    ], text=True, encoding="utf-8")
    objects = [obj for obj in yaml.safe_load_all(rendered) if obj]
    deployment = next(obj for obj in objects if obj["kind"] == "Deployment")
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
    icon = base64.b64encode((ROOT / "web/public/favicon.svg").read_bytes()).decode()
    csv = {
        "apiVersion": "operators.coreos.com/v1alpha1",
        "kind": "ClusterServiceVersion",
        "metadata": {
            "name": f"restorejury.v{args.version}",
            "annotations": {
                "alm-examples": json.dumps(examples),
                "capabilities": "Basic Install",
                "categories": "Database, Monitoring",
                "containerImage": args.image,
                "description": "Scheduled PostgreSQL and MySQL backup restore verification",
                "repository": REPO,
                "support": "RestoreJury",
            },
        },
        "spec": {
            "displayName": "RestoreJury",
            "description": "Verify backups by restoring them into disposable Kubernetes namespaces. "
                           "Run read-only checks and record recovery verdicts and measurements.",
            "version": args.version,
            "minKubeVersion": "1.30.0",
            "maturity": "alpha",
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
            "relatedImages": [{"name": "operator", "image": args.image}],
        },
    }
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
            {"image": "quay.io/operator-framework/scorecard-test:v1.42.3",
             "entrypoint": ["scorecard-test", test],
             "labels": {"suite": "basic" if test.startswith("basic") else "olm", "test": test + "-test"}}
            for test in tests
        ]}],
    })


if __name__ == "__main__":
    main()
