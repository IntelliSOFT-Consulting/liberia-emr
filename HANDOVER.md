# IP handover to the Ministry of Health, Republic of Liberia

Full intellectual property in LiberiaEMR transfers to the **Ministry of Health, Republic of
Liberia**. This is a contractual requirement, and it shapes technical decisions throughout
the repository rather than being a clause bolted on at the end.

## What handover actually requires

A handover that only transfers a licence is not a handover. The MOH must be able to
**operate, modify and rebuild** this system without the original delivery team. Three things
have to be true:

### 1. Everything is reproducible from configuration

Any release can be rebuilt from a git tag: `distribution/distro.properties` pins every
platform, community module and shipped frontend module version; `content-packages/` holds
all clinical content and configuration; and `scripts/build/build-distribution.sh` builds the
content packages (`mvn package`) and, inside the backend image, `modules/liberiaemr` from the
tag's own source. The one input fetched at build time is the CIEL dictionary: the OCL
collection export pinned as `ocl.collection.version`, which needs `OCL_API_TOKEN`. There is
no build step that depends on a machine, a person, or an undocumented artefact.

This is why configuration is deliberately **not** included in backups — it is reproducible
from the tag. It is also why `latest` and `-SNAPSHOT` are forbidden: a release that cannot be
rebuilt identically has not really been handed over.

### 2. We stay on the community mainline

The project stays on OpenMRS community releases. A large maintained fork would hand the MOH
a system only its authors can upgrade.

Where a community component genuinely needs changing, the change is upstreamed
(`packages/modify-pr/`), and every patch carries a required upstream PR link. Where no
community component exists, we build a normal module — an O3 frontend module
(`packages/esm-*`) or an OpenMRS backend module (`modules/liberiaemr`) — greenfield, not a
fork.

### 3. The reasoning is transferable, not just the code

- [`docs/adr/`](docs/adr/) — why each significant decision was made, so it is not
  re-litigated by whoever maintains this next
- [`docs/runbooks/`](docs/runbooks/) — written to be followed by someone who did not build
  the system
- [`docs/metadata-specs/`](docs/metadata-specs/) — the clinical specification behind the
  metadata
- [`docs/security/`](docs/security/) — how each contractual control is enforced, **including
  which ones are still open**

That last point matters: a handover document that lists only what works is a sales document.
The security mapping and the go-live checklist name the open items explicitly.

## What the MOH receives

| | |
| --- | --- |
| Source | This repository, complete history |
| Content packages | Versioned Maven ZIPs, built from the tag by the root reactor and baked into the backend image; not published to a registry |
| Backend module | `modules/liberiaemr` — built from the tag into the backend image; also published to Repsy |
| Frontend modules | Four `@liberiaemr/esm-liberia-*` ESMs, published to npm; all four pinned in `distro.properties` |
| Images | Immutable, versioned, published to the registry |
| Documentation | Architecture, ADRs, runbooks, metadata specs, security mapping |
| Test suites | API, E2E, manual scripts, UAT records, upgrade harness |

## Registries and accounts to transfer

Published artefacts sit in accounts the delivery team created. Each must move to an
MOH-controlled owner, and the matching GitHub secrets be re-issued, before handover is
complete:

| Registry | Namespace | Holds | Published by | GitHub secrets / environment |
| --- | --- | --- | --- | --- |
| npm | `@liberiaemr` | The four ESMs | `packages.yml` | No secret. Trusted publishing from `npm-publish`, set on each package on npmjs.com; if the repository moves, set it again |
| Repsy | `intellisoftdev/liberiaemr` | `liberiaemr-omod` | `modules.yml` | `REPSY_USERNAME`, `REPSY_PASSWORD` in `repsy-publish` |
| Docker Hub | `intellisoftdev` | `:latest` and `:<sha>` images from `main` (dev) | `ci.yml` | `DOCKERHUB_USERNAME`, `DOCKERHUB_TOKEN` |
| GHCR | `ghcr.io/intellisoft-consulting` | Release images (the push step is still a stub) | `release.yml` | None — the per-run `GITHUB_TOKEN` with `packages: write`; moves with the GitHub organisation |

The same applies to the GitHub repository itself and to the other secrets its workflows
read (`OCL_API_TOKEN`, `SONAR_TOKEN`, `SONAR_HOST_URL`, `NVD_API_KEY`, `ANTHROPIC_API_KEY`,
and the dev deploy's `DEV_*`).

## What the MOH must hold, and we must not

- Production secrets and credentials — the MOH secret store, never this repository
- TLS certificates and their lifecycle
- OCL/CIEL subscription credentials
- DHIS2 credentials and the data-element mappings
- Any production database or backup

`scripts/validate/no-secrets.sh` enforces the repository side of this in CI.

## Licence

The WHO growth standard tables are GPL-3; the rest is Mozilla Public License 2.0 with Healthcare
Disclaimer, consistent with OpenMRS, including the custom components in `packages/` and `modules/`.

The WHO tables are data files, kept apart from the code. They are in two places, each with its
source, changes and the licence text:

- [`packages/esm-liberia-patient-chart-extension/who-growth-standards/`](packages/esm-liberia-patient-chart-extension/who-growth-standards/NOTICE.md),
  for the growth chart and the weight-for-length/height score at triage
- [`modules/mambaetl/`](modules/mambaetl/api/src/main/resources/META-INF/who-growth-standards/NOTICE.md),
  for the nutrition indicators

A licence review is recorded as open. It is to be done before a facility release and covers the two
licences in one published package, the licence named in that package's metadata, and distribution to
the MOH.

## Handover readiness

Handover is not complete while the ICT Unit has not rehearsed the runbooks. An operations
team that has never restored a backup or executed the disaster-recovery procedure has been
given documents, not a capability. See the operations section of
[docs/runbooks/go-live.md](docs/runbooks/go-live.md).
