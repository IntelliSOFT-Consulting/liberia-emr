# packages/

LiberiaEMR's own O3 frontend modules (**Custom Build**, IMPLEMENTATION.md §3) and the
tracking records for patches to community code (**Modify + PR**).

| Directory | npm package | Pinned in `distro.properties` | What it is |
| --- | --- | --- | --- |
| [`esm-liberia-epartograph-app/`](esm-liberia-epartograph-app/) | `@liberiaemr/esm-liberia-epartograph-app` | `1.0.0-pre.394` | WHO-aligned electronic partograph in the patient chart |
| [`esm-liberia-login-app/`](esm-liberia-login-app/) | `@liberiaemr/esm-liberia-login-app` | `10.0.0-pre.394` | Replaces core `@openmrs/esm-login-app`; adds forgot/reset password |
| [`esm-liberia-patient-chart-extension/`](esm-liberia-patient-chart-extension/) | `@liberiaemr/esm-liberia-patient-chart-extension` | `1.0.1-pre.394` | Configurable obs-by-encounter widget (TB Screening today) |
| [`esm-liberia-sync-status-app/`](esm-liberia-sync-status-app/) | `@liberiaemr/esm-liberia-sync-status-app` | `1.0.0-pre.330` | National sync status page, shown at central only |
| [`esm-liberia-reports-app/`](esm-liberia-reports-app/) | `@liberiaemr/esm-liberia-reports-app` | `1.0.0-pre.330` | MOH indicator report runner |
| [`esm-liberia-audit-log-app/`](esm-liberia-audit-log-app/) | `@liberiaemr/esm-liberia-audit-log-app` | `1.0.0-pre.330` | The ICT Unit's audit log viewer (MOH ICT SOP B3) |
| [`esm-liberia-remote-search-app/`](esm-liberia-remote-search-app/) | `@liberiaemr/esm-liberia-remote-search-app` | `1.0.0-pre.330` | Finds a patient on the central server and imports them |
| [`modify-pr/`](modify-pr/) | — | — | Sidecars tracking each patch to a community component and its upstream PR |

A module reaches the image only through its pin: `distribution/frontend/Dockerfile` runs
`openmrs assemble` against a config generated from `distribution/distro.properties`, which
downloads each pinned version from npm. Nothing is mounted from a git checkout.

## CI and publishing

Two workflows touch these packages.

**`ci.yml`, job `frontend` (Custom Build ESMs)** — on every PR, part of the required CI gate:

| Package | Runs |
| --- | --- |
| login app | `yarn install --frozen-lockfile`, `yarn typescript`, `yarn test`, `yarn build` |
| sync status app | `yarn install --frozen-lockfile`, `yarn typescript`, `yarn test`, `yarn build` |
| reports app | `yarn install --frozen-lockfile`, `yarn typescript`, `yarn test`, `yarn build` |
| audit log app | `yarn install --frozen-lockfile`, `yarn lint`, `yarn typescript`, `yarn test`, `yarn build` |
| e-partograph | `yarn install --frozen-lockfile`, `yarn typescript`, `yarn test`, `yarn build` |
| patient chart extension | `yarn install --frozen-lockfile`, `yarn typescript`, `yarn test`, `yarn build` |
| remote search app | not listed; `packages.yml` tests it |

**`packages.yml` (Packages CI / CD)** — on pushes and PRs to `main` that touch `packages/**`,
on a GitHub release, and on manual dispatch. It loops over every `packages/*` whose
`package.json` is not `"private": true`:

1. **Build** (every trigger): `yarn install --frozen-lockfile`, `yarn lint` (only if the
   `package.json` names `"eslint"`), `yarn typescript`,
   `yarn test`, `yarn build`. A failure here stops both publish jobs below.
2. **Pre-release** (push to `main` only): publishes `<base version>-pre.<run number>` with
   dist-tag `next`, for each package that differs from its last pre-release
   (`scripts/build/package-changed.sh`). Unchanged packages keep their version, so the numbers of
   the packages differ. A version already on npm is skipped.
3. **Stable** (release created): publishes the release tag, minus any leading `v`, with
   dist-tag `latest` — the **same version for every package**, whatever its `package.json`
   says.

Both publish jobs run in the `npm-publish` environment and use npm **trusted publishing**: there is
no token. Each package's settings on npmjs.com name this repository, `packages.yml` and
`npm-publish`, and its `repository.url` must be this repository. **A new package** cannot be created
this way: a maintainer publishes its first version by hand, then adds the trusted publisher.

One package's failure does not stop the others; the job fails at the end and names them.

**Publishing does not deploy.** The image takes only what `distro.properties` pins. After a
publish, re-pin deliberately to the exact version you verified — never to `next` or
`latest` (IMPLEMENTATION.md §6).
