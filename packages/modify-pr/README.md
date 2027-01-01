# Modify + PR

**Build class: Modify + PR** (IMPLEMENTATION.md §3).

A change to a community component that **will be upstreamed**. Sustainability for this
project means staying on the OpenMRS community mainline with full IP handover to the MOH —
so a fork we maintain forever is a failure mode, not a solution.

## The rule

Every patch in `.patches/` must have an open or merged upstream PR. A patch with no PR link
is a fork, and a fork is what this directory exists to prevent.

## Layout

`.patches/` holds the **sidecar** — the tracking record. The patch body lives where the
build that applies it can reach it, because each is a Docker build input:

| Patches | Body lives in | Applied by |
| --- | --- | --- |
| Frontend ESMs (compiled bundle) | `distribution/frontend/patch-*.cjs` | a `COPY` + `RUN node …` pair in `distribution/frontend/Dockerfile`, after `openmrs assemble` |
| dbsync (source) | `distribution/sync/patches/*.patch` | `distribution/sync/Dockerfile`, which applies everything in `patches/` |
| auditlog module (source) | `distribution/backend/patches/auditlog/*.patch` | the `auditlog` stage of `distribution/backend/Dockerfile` |
| bedmanagement module (source) | `distribution/backend/patches/bedmanagement/*.patch` | the `bedmanagement` stage of `distribution/backend/Dockerfile` |

```
.patches/
└── 0001-<component>-<summary>.md     # sidecar, one per patch
```

The sidecar records:

| Field | |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-patient-chart` |
| Upstream PR | link — **required** |
| Component version patched | the exact version pinned in `distro.properties` |
| Why not configuration | why this could not be done in a content package |
| Removal condition | the upstream release that makes the patch unnecessary |
| Owner | who is chasing the PR |

## Current patches

| Component (pinned version) | Patch | Sidecar | Upstream PR |
| --- | --- | --- | --- |
| `openmrs-dbsync` (`sync.dbsync=4.0.0`) | `distribution/sync/patches/0001-allow-openmrs-2.8.patch` | [`0001-openmrs-dbsync-allow-openmrs-2.8.md`](.patches/0001-openmrs-dbsync-allow-openmrs-2.8.md) | [mekomsolutions/openmrs-dbsync#12](https://github.com/mekomsolutions/openmrs-dbsync/pull/12) |
| `openmrs-dbsync` (`sync.dbsync=4.0.0`) | `distribution/sync/patches/0002-sync-allergy-reactions.patch` | [`0022-openmrs-dbsync-allergy-reactions.md`](.patches/0022-openmrs-dbsync-allergy-reactions.md) | **none yet** (sidecar says TODO) |
| `openmrs-module-bedmanagement` (`source.bedmanagement.commit=c346b7b`, tag 7.2.0) | `distribution/backend/patches/bedmanagement/0001-end-visit-without-bed-write-privileges.patch` | [`0005-openmrs-module-bedmanagement-end-visit-without-bed-write.md`](.patches/0005-openmrs-module-bedmanagement-end-visit-without-bed-write.md) | [openmrs/openmrs-module-bedmanagement#119](https://github.com/openmrs/openmrs-module-bedmanagement/pull/119) |
| `openmrs-module-bedmanagement` (`source.bedmanagement.commit=c346b7b`, tag 7.2.0) | `distribution/backend/patches/bedmanagement/0002-backport-bed-39-prevent-premature-flush.patch` | [`0006-openmrs-module-bedmanagement-backport-bed-39.md`](.patches/0006-openmrs-module-bedmanagement-backport-bed-39.md) | [openmrs/openmrs-module-bedmanagement#116](https://github.com/openmrs/openmrs-module-bedmanagement/pull/116) (merged; backport) |
| `openmrs-module-auditlog` (`source.auditlog.commit=63579af`) | `distribution/backend/patches/auditlog/0001-previous-items-of-a-list.patch` | [`0021-openmrs-module-auditlog-list-collections.md`](.patches/0021-openmrs-module-auditlog-list-collections.md) | **none yet** (sidecar says TODO) |
| `esm-service-queues-app` (`11.1.0`) | `distribution/frontend/patch-service-queues-location.cjs` | [`0001-esm-service-queues-app-default-queue-location.md`](.patches/0001-esm-service-queues-app-default-queue-location.md) | **none yet** (sidecar says TODO) |
| `esm-service-queues-app` (`11.1.0`) | `distribution/frontend/patch-service-queues-serve-redirect.cjs` | [`0008-esm-service-queues-app-serve-redirect.md`](.patches/0008-esm-service-queues-app-serve-redirect.md) | **none yet** (sidecar says TODO) |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-checkbox.cjs` | [`0007-esm-form-engine-app-checkbox-required.md`](.patches/0007-esm-form-engine-app-checkbox-required.md) | [openmrs/openmrs-esm-form-engine-lib#840](https://github.com/openmrs/openmrs-esm-form-engine-lib/pull/840) |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-schema-identity.cjs` | [`0011-esm-form-engine-app-schema-identity.md`](.patches/0011-esm-form-engine-app-schema-identity.md) | **none yet** (sidecar says TODO) |
| `esm-extensions` in the app shell (`spa.core=10.0.0`) | `distribution/frontend/patch-extension-slot-state.cjs` | [`0012-esm-extensions-slot-state.md`](.patches/0012-esm-extensions-slot-state.md) | none needed: fixed upstream in `11.0.0` |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-repeat-rows.cjs` | [`0014-esm-form-engine-app-repeat-rows.md`](.patches/0014-esm-form-engine-app-repeat-rows.md) | none needed: fixed upstream in library `5.0.1-pre.2871` |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-reopened-rows.cjs` | [`0015-esm-form-engine-app-reopened-rows.md`](.patches/0015-esm-form-engine-app-reopened-rows.md) | **none yet** (sidecar says TODO) |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-refused-values.cjs` | [`0016-esm-form-engine-app-refused-values.md`](.patches/0016-esm-form-engine-app-refused-values.md) | **none yet** (sidecar says TODO) |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-blank-answers.cjs` | [`0018-esm-form-engine-app-blank-answers.md`](.patches/0018-esm-form-engine-app-blank-answers.md) | **none yet** (sidecar says TODO) |
| `esm-form-engine-app` (`12.3.4`) | `distribution/frontend/patch-form-engine-visit-date.cjs` | [`0019-esm-form-engine-app-visit-date.md`](.patches/0019-esm-form-engine-app-visit-date.md) | **none yet** (sidecar says TODO) |
| Programs, conditions, orders, medications, tests, chart, banner and task list apps (`12.3.4`), `esm-appointments-app` (`11.1.0`), `esm-dispensing-app` (`1.11.1`) | `distribution/frontend/patch-picked-dates.cjs` | [`0020-esm-apps-picked-dates.md`](.patches/0020-esm-apps-picked-dates.md) | **none yet** (sidecar says TODO) |
| `esm-patient-registration-app` (`11.1.0`) | `distribution/frontend/patch-patient-registration.cjs` | **none** | **none recorded** |
| `esm-patient-registration-app` (`11.1.0`) | `distribution/frontend/patch-patient-registration.cjs` (skip logic and radio entries) | [`0009-esm-patient-registration-app-skip-logic.md`](.patches/0009-esm-patient-registration-app-skip-logic.md) | [openmrs/openmrs-esm-patient-management#2741](https://github.com/openmrs/openmrs-esm-patient-management/pull/2741) |
| `esm-patient-orders-app` (`12.3.4`) | `distribution/frontend/patch-patient-orders.cjs` | **none** | **none recorded** |
| `esm-dispensing-app` (`1.11.1`) | `distribution/frontend/patch-dispensing-pharmacy.cjs` | [`0013-esm-dispensing-app-pharmacy.md`](.patches/0013-esm-dispensing-app-pharmacy.md) | **none yet** (sidecar says TODO) |
| `esm-patient-vitals-app` (`12.3.4`) | `distribution/frontend/patch-vitals-row-actions.cjs` | [`0017-esm-patient-vitals-app-row-actions.md`](.patches/0017-esm-patient-vitals-app-row-actions.md) | **none yet** (sidecar says TODO) |
| `esm-billing-app` (`1.3.1`) | `distribution/frontend/patch-billing-cancelled-payments.cjs` | [`0021-esm-billing-app-cancelled-payments.md`](.patches/0021-esm-billing-app-cancelled-payments.md) | **none yet** (sidecar says TODO) |
| `esm-patient-orders-app` and `esm-patient-medications-app` (`12.3.4`) | `distribution/frontend/patch-order-server-time.cjs` | [`0010-esm-patient-chart-order-server-time.md`](.patches/0010-esm-patient-chart-order-server-time.md) | [openmrs/openmrs-esm-patient-chart#3507](https://github.com/openmrs/openmrs-esm-patient-chart/pull/3507) (merged; same fix for 12.3.4) |

The dbsync reactions patch, the two service-queues patches, five form-engine patches (schema, reopened rows, refused values, blank answers and visit date), the dispensing patch, the vitals patch, the picked-dates patch and the rows without a sidecar
break [the rule](#the-rule) as things stand: no upstream PR link, and two have no sidecar at all.

## Before adding a patch

Ask, in order:

1. Can this be **configuration** instead? Most of what looks like a code change is a
   runtime config key. That is the `Configure` class and belongs in `content-packages/`.
2. Can this be a **new extension** in a Custom Build ESM plugged into an existing slot?
   That is the `Custom Build` class and needs no patch at all.
3. Only if neither works: patch, and open the PR **in the same week**.

## When the PR merges

Bump the pinned version in `distribution/distro.properties`, delete the patch body, the
Dockerfile lines that apply it and the sidecar, and note it in the release. A patch that
outlives its upstream release is dead weight that silently reapplies against code that has
moved.

## Review

Patches are reviewed by the senior engineer, not the developer who wrote them
(IMPLEMENTATION.md §11).
