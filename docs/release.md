# Release and verify RestoreJury

The [v1.0.0 release](https://github.com/ahmershahdev/restorejury/releases/tag/v1.0.0) contains the Helm chart,
OLM bundle archive and SHA-256 checksums. The signed runtime images and operator bundle are public in GHCR.

| Artifact | Reference |
| --- | --- |
| Operator image | `ghcr.io/ahmershahdev/restorejury-operator:1.0.0` |
| API image | `ghcr.io/ahmershahdev/restorejury-api:1.0.0` |
| Helm chart | `oci://ghcr.io/ahmershahdev/restorejury`, version `1.0.0` |
| OLM bundle | `ghcr.io/ahmershahdev/restorejury-bundle:1.0.0` |

Download the release archives and verify their checksums:

```sh
gh release download v1.0.0 --repo ahmershahdev/restorejury
sha256sum --check SHA256SUMS
```

The OCI chart contains the same archive and pins both signed runtime image digests.

```sh
helm pull oci://ghcr.io/ahmershahdev/restorejury --version 1.0.0
```

Sigstore's keyless signatures use the publishing workflow's GitHub Actions identity. Verify either of the
runtime images or the OLM bundle by replacing `image` with its registry reference.

```sh
image=ghcr.io/ahmershahdev/restorejury-operator@sha256:bc01065910678b4eef19b72556121e198e4fba42cee2001fa5369aa7a7bd07f9
cosign verify "$image" \
  --certificate-identity 'https://github.com/ahmershahdev/restorejury/.github/workflows/publish.yml@refs/tags/v1.0.0' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

Inspect the SPDX SBOM for a platform of the signed image index:

```sh
docker buildx imagetools inspect "$image" --format '{{ json (index .SBOM "linux/amd64").SPDX }}'
```

The [publication workflow](https://github.com/ahmershahdev/restorejury/actions/runs/50669619656) verifies both
AMD64 and ARM64 SBOMs and the signature on each runtime image index.

## Artifact Hub

The release packages include Artifact Hub-compatible chart and CSV metadata. The repositories are ready
for registration in the [Artifact Hub control panel](https://artifacthub.io/control-panel/repositories).

| Kind | Repository URL | Branch |
| --- | --- | --- |
| Helm charts | `oci://ghcr.io/ahmershahdev/restorejury` | — |
| OLM operators | `https://github.com/ahmershahdev/restorejury/bundle` | `main` |

Artifact Hub indexes repositories after registration. Verified publisher metadata can be added using each
repository ID provided by Artifact Hub. See the [repository guide](https://artifacthub.io/docs/topics/repositories/).
