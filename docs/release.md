# Release and verify RestoreJury

The [v1.0.1 release](https://github.com/ahmershahdev/restorejury/releases/tag/v1.0.1) contains the Helm chart,
OLM bundle archive and SHA-256 checksums. The signed runtime images and operator bundle are public in GHCR.

| Artifact | Reference |
| --- | --- |
| Operator image | `ghcr.io/ahmershahdev/restorejury-operator:1.0.1` |
| API image | `ghcr.io/ahmershahdev/restorejury-api:1.0.1` |
| Helm chart | `oci://ghcr.io/ahmershahdev/restorejury`, version `1.0.4` |
| OLM bundle | `ghcr.io/ahmershahdev/restorejury-bundle:1.0.1` |

Download the release archives and verify their checksums:

```sh
gh release download v1.0.1 --repo ahmershahdev/restorejury
sha256sum --check SHA256SUMS
```

The OCI chart contains the same archive and pins both signed runtime image digests.

```sh
helm pull oci://ghcr.io/ahmershahdev/restorejury --version 1.0.4
```

Sigstore's keyless signatures use the publishing workflow's GitHub Actions identity. Verify either of the
runtime images or the OLM bundle by replacing `image` with its registry reference.

```sh
image=ghcr.io/ahmershahdev/restorejury-operator@sha256:d13f5ee87bb212e0ead7f59eeacce694e9570dfd5f87caec5765fdf178ba2779
cosign verify "$image" \
  --certificate-identity 'https://github.com/ahmershahdev/restorejury/.github/workflows/publish.yml@refs/tags/v1.0.1' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

Inspect the SPDX SBOM for a platform of the signed image index:

```sh
docker buildx imagetools inspect "$image" --format '{{ json (index .SBOM "linux/amd64").SPDX }}'
```

The [publication workflow](https://github.com/ahmershahdev/restorejury/actions/runs/50836285481) verifies both
AMD64 and ARM64 images with Trivy, their SBOMs and the signature on each runtime image index.

## Artifact Hub

The Helm chart and OLM operator repositories are registered in Artifact Hub. Chart-only packaging updates
are published independently of runtime releases, with the application version and pinned image digests preserved.

| Kind | Artifact Hub package | Repository URL | Branch |
| --- | --- | --- | --- |
| Helm charts | [RestoreJury Helm](https://artifacthub.io/packages/helm/restorejury/restorejury) | `oci://ghcr.io/ahmershahdev/restorejury` | — |
| OLM operators | [RestoreJury OLM](https://artifacthub.io/packages/olm/restorejury-operator/restorejury) | `https://github.com/ahmershahdev/restorejury/bundle/generated` | `main` |

Artifact Hub indexes repositories periodically. The chart and bundle are available directly from GHCR while indexing runs.

The [Helm publishing workflow](https://github.com/ahmershahdev/restorejury/actions/workflows/publish-helm.yml)
publishes and verifies ownership metadata, checks the runtime signatures and signs the new chart version.
Artifact Hub reads the OLM repository metadata directly from Git.

Verify chart version 1.0.4 with Cosign:

```sh
cosign verify ghcr.io/ahmershahdev/restorejury:1.0.4 \
  --certificate-identity https://github.com/ahmershahdev/restorejury/.github/workflows/publish-helm.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```
