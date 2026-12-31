# Runbook — local development environment

How to get a LiberiaEMR instance running on your own machine and iterate on it. For a
training room, use [demo-stack.md](demo-stack.md); for a facility, [deploy.md](deploy.md).

Verified on 2026-07-30, macOS/arm64 with Colima. Where something does **not** work yet, this
says so and names what is missing — an instruction that has never been run is a guess.

## Prerequisites

| | |
| --- | --- |
| Docker + Compose v2 | Everything runs in containers. ~8 GB available to the VM. |
| Java 17 + Maven | Content packages and the backend module (§4.2) build on the host as well as in the image. |
| Node 22 + Yarn 1 | **Only** for frontend module work (§4.1). CI uses Node 22; every package's `yarn.lock` is a Yarn 1 lockfile. |

Ports 80 and 443 must be free. Colima only mounts paths under `$HOME`, so anything you
bind-mount (certificates, a module checkout) has to live there, not in `/tmp`.

## 1. First run — a complete stack

The fastest way to something you can click around in is the demo stack:
[demo-stack.md](demo-stack.md) steps 1–4. In short:

```bash
./scripts/build/build-distribution.sh --version 1.0.0 --site careysburg --demo
cp distribution/env/demo.env.example distribution/env/demo.env   # then edit it
./scripts/deploy/deploy-facility.sh --env distribution/env/demo.env --demo --local
```

15–25 minutes to build cold, 5–10 for the first boot. Drop `--demo` from both commands for a
production-shaped stack with no demo content — which is what you want when checking how the
Liberia configuration behaves on its own:

```bash
./scripts/build/build-distribution.sh --version 1.0.0 --site careysburg
./scripts/deploy/deploy-facility.sh --env distribution/env/demo.env --local
```

The env file still wants to be a throwaway (`demo.env`, or a copy of `facility.env.example`
with the database and `ARTEMIS_URL` pointed somewhere local) — without `--demo` the compose
overlay that neutralises sync is not applied. The deploy prompts you to confirm that, and
warns if `ARTEMIS_URL` still points at the real central broker.

`--local` matters in both cases: without it the deploy pulls from the registry and fails on a
tag nobody has pushed. It is the flag that says "run what this daemon already has", so the
images it starts are unpublished — a facility still deploys a published tag ([ADR
0001](../adr/0001-two-artefact-model.md)).

## 2. Content changes — the loop you will live in

Configuration is baked into the backend image, so editing a CSV means rebuilding that image.
Validate first; it is seconds against minutes.

```bash
./scripts/validate/validate-content.sh          # JSON, CSV, collisions, variables, versions
mvn -B -q -DskipTests package                   # resolves ${var.*} into */target/configuration

docker build -f distribution/backend/Dockerfile \
  --build-arg SITE_PACKAGE=liberiaemr-site-careysburg \
  --build-arg DEMO_PACKAGE=liberiaemr-demo \
  --build-arg LIBERIAEMR_VERSION=1.0.0 \
  -t ghcr.io/intellisoft-consulting/liberia-emr-backend-demo:1.0.0 .

cd distribution/compose/facility
docker compose -f docker-compose.yml -f docker-compose.demo.yml \
  --env-file ../../env/demo.env up -d backend
```

Omit `DEMO_PACKAGE` and the second `-f` for a non-demo stack.

**Initializer is idempotent**, so a restart re-applies changed metadata against the existing
database — about two minutes. You need a full reset (`down -v`, then `OMRS_CREATE_TABLES=true`)
only when you change something append-only (a UUID, a concept datatype) or want to prove a
clean install.

**Read the log, do not trust the health check.** `OMRS_CONFIG_INITIALIZER_STARTUP_LOAD` is
`continue_on_error` in both compose files — deliberately, see
[demo-stack.md](demo-stack.md) "Known gaps" — so metadata errors do not fail the boot:

```bash
docker compose -f docker-compose.yml -f docker-compose.demo.yml \
  --env-file ../../env/demo.env logs backend | grep -iE 'ERROR|Exception' | head -40
```

Four failure modes account for most of what you will see there, all of which fail *silently*
in the sense that the stack still comes up:

- `'${var.x}' did not pass the soft check for being a valid OpenMRS UUID` — the variable is
  not declared in any `variables.properties`, or you edited the source tree and rebuilt the
  image without re-running `mvn package`.
- A row rejected for a value that is obviously a list — Initializer separates multi-value
  fields with **`;`**, not `,`.
- Metadata that simply is not there — two layers shipping the same file name, where the
  later layer replaces the earlier one. `validate-content.sh` fails on this now.
- `Concept Source is required` — CIEL is not loaded on any local build; see §5.

### 2.1 A new or changed login role: check that it can sign in

A role that loads cleanly can still leave its users unable to use O3, and an admin login will
never show it. Check with a user holding **that role alone**:

1. Add the role to `ROLES` in `qa/e2e/cypress/e2e/RoleSignIn.cy.ts`, with `clinical: true`
   only if it works the patient queue, and otherwise the `dashboard` it lands on (its name, its
   side-navigation title and a text its page shows on a facility stack). Sync Sender and Sync
   Receiver are service accounts and are not listed.
2. Run that spec against your demo stack (see [qa/e2e/README.md](../../qa/e2e/README.md)). It
   creates the user, signs in through the login page and location picker, and fails if O3
   sends the user back to `/login`.
3. By hand, the same check is: sign in as the user, open `/openmrs/ws/rest/v1/session` in the
   same browser, and confirm `user.person` and `sessionLocation` are both present.

A role needs **no** privilege to sign in: O3 needs the user's own person in the session, and
`modules/liberiaemr` adds it (`OwnPersonSessionAdvice`) for users without `Get People`. Do not
grant `Get People` to make a sign-in work; if `user.person` is missing, the module is not
running or the advice has stopped matching the REST module's session controller.

The spec also fails if the role's landing page makes a REST call that answers an error or
shows an error notification (LE-395). A role that works the patient queue needs the queue and
visit privileges in [the service queue table](../security/moh-ict-sop-mapping.md#the-service-queue-le-395);
a role that does not sees no clinical dashboard, because `config-national.json` shows each one
only to holders of the privileges its data needs. A new RefApp home dashboard needs the same
`Display conditions` there.

The spec also fails if the role lands on the home app's "dashboard you are looking for does not
exist" tile (LE-397). A role that does not work the queue must land on a dashboard of its own:

- If its app registers one in `homepage-dashboard-slot` (as the reports, audit log and sync
  status apps do, gated in their `routes.json`), name it for the role in `defaultDashboardPerRole`
  under `@openmrs/esm-home-app` in `config-national.json`. The key is the role's name and the
  value the dashboard's name, the path after `/home/`
  ([table](../security/moh-ict-sop-mapping.md#landing-pages-and-the-app-menu-le-397)).
- If the app has none yet, add one: a link extension in `homepage-dashboard-slot` whose `meta`
  names the dashboard and its slot, and the page registered in that slot, both carrying the
  page's privilege (see `src/home-dashboard/` in any of those apps).

Open the app menu as the user too. Every entry must be one the role can use, and opening the
menu must make no failing call: gate a RefApp entry in `app-menu-slot` in `config-national.json`,
and a LiberiaEMR entry by the privilege its endpoint checks in its `routes.json`.

An ESM change reaches the served SPA only after `packages.yml` publishes it from `main` and
`distro.properties` is re-pinned in a follow-up PR. Until then `RoleSignIn.cy.ts` serves this
checkout's builds of the dashboard apps (`qa/e2e/cypress/support/local-esm.ts`), so build them
first: `yarn install --frozen-lockfile && yarn build` in each `packages/esm-liberia-*` app the
spec loads.

Initializer applies roles by UUID and rewrites an existing role's privileges and inherited roles
from the CSV whenever the file changes, so a deployed role picks up the change on the next start.

## 3. Frontend runtime configuration

`configuration/frontend_configuration/config-*.json` is collected in layer order into the
frontend image, and the app shell resolves its config list from the HTML it was **built**
with. `SPA_CONFIG_URLS` in the compose files is inert against our nginx image — it exists so
the build can diff intent against what was collected. So a config change means rebuilding the
frontend image:

```bash
mvn -B -q -DskipTests package
./scripts/build/collect-frontend-config.sh --site careysburg --demo true \
  --out distribution/frontend/config
docker build -f distribution/frontend/Dockerfile \
  --build-arg SPA_CORE=10.0.0 \
  --build-arg "SPA_CONFIG_URLS=$(paste -sd, distribution/frontend/config/.config-urls)" \
  --build-arg LIBERIAEMR_VERSION=1.0.0 \
  -t ghcr.io/intellisoft-consulting/liberia-emr-frontend-demo:1.0.0 distribution/frontend
docker compose ... up -d frontend
```

Or just re-run `build-distribution.sh`, which does all of it in the right order.

## 4. Custom modules — `packages/` and `modules/`

`modules/` is outside the root Maven reactor and `packages/` is not Maven at all, so
`mvn package` at the root builds neither.

### 4.1 Frontend modules (`packages/esm-liberia-*`)

| Package | What | In the frontend image |
| --- | --- | --- |
| `esm-liberia-epartograph-app` | WHO-aligned electronic partograph | pinned in `distro.properties` |
| `esm-liberia-login-app` | login, loading and location-picker pages | pinned in `distro.properties` |
| `esm-liberia-patient-chart-extension` | configurable obs-by-encounter widget | pinned in `distro.properties` |
| `esm-liberia-sync-status-app` | national sync status page (central) | pinned in `distro.properties` |

The frontend image installs these from npm at the versions pinned in `distro.properties`,
not from this checkout. A change here reaches a stack only once `packages.yml` has published
it and the pin is bumped — never `next` (IMPLEMENTATION.md §6).

Each package is standalone: its own `package.json` and Yarn 1 `yarn.lock`, no workspace
root. The checks CI runs (`packages.yml` on every package when `packages/` changes; `ci.yml` on
every PR, for all but the remote search app) are:

```bash
cd packages/<package>
yarn install --frozen-lockfile
yarn lint          # login, reports and audit log only; the others have no eslint dependency, so CI skips it
yarn typescript
yarn test          # vitest for login, Node's test runner for the patient chart extension, jest for the others
yarn build
```

For the dev server, the standard O3 loop proxies to the stack you already have running.
Not re-verified recently:

```bash
cd packages/esm-liberia-epartograph-app
yarn install
yarn start --backend https://localhost --no-open      # self-signed cert
```

The packages' own `start:local` scripts assume a backend the compose stack does not
provide — it answers on `https://localhost`:

| Package | `start:local` backend | `--config-file` |
| --- | --- | --- |
| e-partograph | `http://localhost:8085` | `config-national.json`, `config-mch.json` |
| patient-chart-extension | `http://localhost:8085` | `config-national.json` |
| login | `http://localhost:8080` | `config-national.json`, `config-mch.json` |
| sync-status | `http://localhost:8085` | none |

The config files are read from `distribution/frontend/config/`, which exists only after a
build (§3, §7).

On a machine with no Node, run it in a container on the compose network, which resolves the
gateway by service name and needs no host toolchain:

```bash
docker run --rm -it --network liberiaemr-facility_liberiaemr -p 8080:8080 \
  -v "$HOME/path/to/esm-liberia-epartograph-app":/app -w /app \
  -e NODE_TLS_REJECT_UNAUTHORIZED=0 node:22-alpine \
  sh -c 'corepack enable && yarn install && \
         ./node_modules/.bin/openmrs develop --host 0.0.0.0 --port 8080 \
           --backend https://gateway --no-open'
```

The checkout must be under `$HOME` for Colima to mount it.

### 4.2 Backend module (`modules/liberiaemr`)

The `liberiaemr` OpenMRS module: rules-based form visibility and the password reset flow.
Its README ([modules/liberiaemr/README.md](../../modules/liberiaemr/README.md)) has the
endpoints, configuration and release rules.

```bash
cd modules/liberiaemr
mvn clean package          # -> omod/target/liberiaemr-<version>.omod; Java 8 target
```

That is what CI's `backend-module` job runs. To try a change on the local stack, rebuild the
backend image exactly as in §2: `distribution/backend/Dockerfile` builds the module from the
source in your checkout and ships the `.omod` beside the pinned ones, so a module change and
a content change are the same loop. Without `--build-arg LIBERIAEMR_VERSION` the module keeps
the pom's `-SNAPSHOT` version, which is fine locally; `build-distribution.sh` always stamps it.
The module is **not** in `distro.properties` — do not add it.

Do not copy a hand-built `.omod` into the running backend container: the next recreate
loses it, and it is the habit IMPLEMENTATION.md §8 forbids anywhere near a facility. An
OpenMRS SDK server (`mvn openmrs-sdk:run`) is the faster loop the module README describes
for development boxes only.

**Password reset mail** needs a relay. Each setting is read from its `LIBERIAEMR_SMTP_*`
variable first, then from the matching global property (`liberiaemr.email.host`, …), then
a built-in default — for the host, `localhost`, where the backend container runs no relay.
With neither the variable nor the property set, no mail is delivered. To exercise the flow
locally, set the
`LIBERIAEMR_SMTP_*` and `LIBERIAEMR_FRONTEND_URL` variables in your local env file (see
`facility.env.example` and [deploy.md](deploy.md)), recreate the backend with `up -d
backend`, and give the test user an email address — the flow matches on the core user
email, not a person attribute.

## 5. What does not work locally, and is not your fault

- **`mvn verify` fails on Apple Silicon.** The packager plugin's `validate-configurations`
  goal starts a testcontainer whose bundled JNA is x86-only, and Colima's socket is not at
  `/var/run/docker.sock`. It fails identically for every package. Locally use
  `mvn package` plus the validate scripts; CI on ubuntu-latest runs the real goal.
- **CIEL is not loaded without an OCL token.** `build-distribution.sh` fetches the
  collections pinned in `distribution/distro.properties` when `OCL_API_TOKEN` is set, and
  warns and continues when it is not. To pull one into an existing checkout by hand, run
  `OCL_API_TOKEN=... scripts/build/fetch-ciel.sh` — it writes a gitignored
  `lib-<collection>-ciel-*.zip` into `content-common/.../ocl/`. Until you do, concepts
  mapping to a CIEL source fail and parts of the MCH content do not load. The demo package's
  own OCL exports do load.
- **A full CIEL export makes a clean install take hours.** ~59,000 concepts and ~300,000
  mappings are imported on first boot before the backend answers `/health/started`; the
  curated collections in `distro.properties` exist to avoid exactly that. If a first boot
  looks hung, check whether the concept count is still climbing before assuming a failure —
  `qa/upgrade/run-clean-install.sh` prints it while it waits.
- **Nothing is pushed to the registry.** Every local run builds its own images; `--local`
  on the deploy script exists for exactly that.

## 6. Reaching the legacy admin UI

`https://localhost/openmrs/` opens the application. `/openmrs/admin/index.htm`, and any other
address that the system does not need, answers with a bare **404 from nginx**. That is the stack
working correctly, not a broken deploy: MOH ICT SOP control D5 disables the legacy admin UI, both
at the gateway and in the backend ([gateway-addresses.md](gateway-addresses.md) has the list of
addresses, and how to add one for a new component). Day to day, use the SPA at
`https://localhost/openmrs/spa/` — its System Administration app covers most of what the legacy UI did — or the REST API, which is not
blocked.

For the parts that have no O3 equivalent yet (Manage Modules, the legacy scheduler,
Advanced Settings), set one variable in your **local** `distribution/env/*.env` — never in
a facility env file:

```bash
echo 'LEGACY_ADMIN_UI=true' >> distribution/env/demo.env
```

Then recreate the two containers that read it:

```bash
cd distribution/compose/facility
docker compose -f docker-compose.yml -f docker-compose.demo.yml \
  --env-file ../../env/demo.env up -d --force-recreate backend gateway
```

`https://localhost/openmrs/admin/index.htm` now loads. Confirm both layers actually
flipped — a `404` means the gateway is still blocking, a `403`/redirect means the backend
is:

```bash
curl -sk -o /dev/null -w '%{http_code}\n' -u admin:Admin123 \
  https://localhost/openmrs/admin/index.htm      # 200
```

Logged out, the same address redirects to `https://localhost/openmrs/login.htm`. The backend
builds that redirect as `http://` and the gateway rewrites it to `https://`, because central
publishes no port 80 (LE-381). To check a running stack, with `off` in place of `on` where the
admin UI is blocked:

```bash
qa/gateway/check-login-redirect.sh --base-url https://localhost --admin-ui on
```

Only `true` and `false` are valid. Any other value names a gateway snippet that does not
exist and nginx refuses to start — deliberately, so a typo cannot read as "allowed". If
the gateway will not come up after you touch this, that is the first thing to check:

```bash
docker compose ... logs gateway | tail -20
```

### `OMRS_CONFIG_MODULE_WEB_ADMIN` only applies to a FRESH install

Setting the variable is not enough on an instance that already has data, and this is easy
to misread as the change not working.

The entrypoint writes it to `/openmrs/openmrs-server.properties` and passes that file as
`-DOPENMRS_INSTALLATION_SCRIPT`. OpenMRS reads an installation script **only while running
the install wizard**. The file it actually uses at runtime is
`/openmrs/data/openmrs-runtime.properties`, which lives in the `openmrs-data` volume, is
generated once on first boot and is never regenerated from the environment afterwards.

So:

| Instance | Effect of `LEGACY_ADMIN_UI=true` |
| --- | --- |
| Fresh install (empty `openmrs-data`) | Both layers flip automatically. |
| Existing install | Gateway unblocks; the backend does **not** — the persisted property still says `false`. |

On an existing instance, set it once by hand and restart the backend:

```bash
docker exec -u root <backend-container> sh -c \
  "sed -i 's/^module\.allow_web_admin=.*/module.allow_web_admin=true/' \
     /openmrs/data/openmrs-runtime.properties"
docker compose --env-file <env> restart backend
```

It only has to be done once per instance; a later clean install picks the value up from
the environment on its own.

When you are done, remove the line from the env file and recreate the two containers again. With
`true` the gateway passes on every address, so a new component that uses an address outside the list
works on your machine and fails in production: test it with the variable unset.

The same variable is what `deploy-dev` sets on the dev server, so dev behaves like your
local box. Production sets nothing and stays blocked; see
[moh-ict-sop-mapping.md](../security/moh-ict-sop-mapping.md) §D5.

## 7. Files that are yours, not the repository's

Git-ignored, and absent from a fresh clone — expect to recreate them:

| Path | How |
| --- | --- |
| `distribution/env/*.env` | copy from the matching `.env.example` |
| TLS certificates | `openssl req -x509 …`, see [demo-stack.md](demo-stack.md) §2 |
| `content-packages/content-demo/…/ocl/*.zip` | `./scripts/build/lift-demo-content.sh --ocl-only` |
| `distribution/backend/modules/`, `distribution/frontend/config/` | generated by the build scripts |

## Before you open a PR

```bash
./scripts/validate/validate-content.sh
./scripts/validate/no-secrets.sh
./scripts/build/lift-demo-content.sh --check    # content-demo still matches upstream 1.9.2
mvn -B clean verify                             # see §5 if you are on Apple Silicon
```

If you touched `modules/liberiaemr`, also run `mvn clean package` there; for a
`packages/` change, the commands in §4.1 for that package.

And the conventions that decide *where* a change goes are in
[CONTRIBUTING.md](../../CONTRIBUTING.md) — classify the change before writing it.
