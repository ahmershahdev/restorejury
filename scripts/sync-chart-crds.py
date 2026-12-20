from pathlib import Path

import yaml

root = Path(__file__).resolve().parents[1]
source = root / "operator/src/main/resources/crds/restorejury.yaml"
destination = root / "charts/restorejury/crds/generated"
for index, crd in enumerate(yaml.safe_load(source.read_text())["items"], 1):
    (destination / f"crd-{index}.yaml").write_text(
        yaml.safe_dump(crd, sort_keys=False), encoding="utf-8"
    )
