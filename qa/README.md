# QA — per SQM Framework v1.0

| Directory | Type | Who |
| --- | --- | --- |
| [`api/`](api/) | Automated API tests: so far the MFL sync contract suite and its stub MFL | QA Engineer directs; developers contribute |
| [`e2e/`](e2e/) | Automated Cypress tests | QA Engineer directs |
| [`manual/`](manual/) | Manual and exploratory testing | Tester executes against QA Engineer's plan |
| [`uat/`](uat/) | UAT scripts and sign-off | MOH / UNFPA / facility staff execute |
| [`upgrade/`](upgrade/) | Clean-install and upgrade harness | **Runs on every release** |
| [`sync/`](sync/) | Facility→central sync checks and drills | CI runs three; the rest run against staging stacks |
| [`gateway/`](gateway/) | Redirects through the gateway stay on https (LE-381), and it passes on only the addresses that the system needs (LE-679) | CI, against a stub, the end-to-end stack and both dev servers |
| [`reporting/`](reporting/) | Indicator-report fixtures and hand-computed expected values (LE-336) | Loaded onto staging or throwaway stacks; the report tests follow |

Test **strategy and review** sit with the QA Engineer. Support and junior roles execute
against that strategy and do not own it (IMPLEMENTATION.md §11).

## Tests that live outside `qa/`

Unit tests sit with the code they test and run in [`ci.yml`](../.github/workflows/ci.yml):

| Where | CI job | Command |
| --- | --- | --- |
| Maven reactor (`content-packages/`) | `build-test` | `mvn -B clean verify` |
| [`modules/liberiaemr`](../modules/liberiaemr/) — `api` and `omod` unit tests | `backend-module` | `mvn -B clean package` in `modules/liberiaemr` |
| `packages/esm-liberia-login-app` | `frontend` | `yarn typescript`, `yarn test` (Vitest) |
| `packages/esm-liberia-patient-chart-extension` | `frontend` | `yarn typescript`, `yarn test` (Node's test runner) |
| `packages/esm-liberia-epartograph-app`, `esm-liberia-sync-status-app`, `esm-liberia-reports-app`, `esm-liberia-audit-log-app` | `frontend` | `yarn typescript`, `yarn test` (Jest) |
| `packages/esm-liberia-remote-search-app` | none; `packages.yml` runs it when `packages/` changes | `yarn typescript`, `yarn test` (Jest) |

`modules/liberiaemr` is not in the root reactor, so `build-test` does not run its tests;
only `backend-module` does.

## The two tests every release must pass

1. **Clean install** — empty database → Initializer loads all metadata → O3 launches.
2. **Upgrade from the previous production database** — migrations run → Initializer updates
   metadata → **existing patient data stays valid**.

A clean install passing tells you almost nothing about an upgrade. Only the upgrade test
surfaces UUID collisions, changed concept datatypes, retired metadata still referenced by
patient data, and altered workflow semantics — the exact failures that hurt most, because
they land on a database that already has patients in it.

See [`upgrade/`](upgrade/). Both are implemented and run in CI, where the upgrade starts from
`main`. The release pipeline's upgrade from the previous release is wired but has not run yet.
