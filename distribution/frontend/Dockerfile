# LiberiaEMR frontend image
#
# = O3 app shell + exact frontend-module versions + runtime configuration + branding +
# translations. Immutable and versioned (liberia-emr-frontend:x.y.z).
# See IMPLEMENTATION.md §8.

# ---------------------------------------------------------------------------
# Stage 1 — assemble the SPA from the pinned import map
# ---------------------------------------------------------------------------
FROM node:20-alpine AS assemble

WORKDIR /app

# The `openmrs` CLI IS the app shell, so its version is spa.core and nothing else. SPA_CORE is
# passed in by scripts/build/build-distribution.sh straight from distro.properties. The
# install comes from cli/package-lock.json, and the build fails if the locked CLI is not
# spa.core: moving spa.core means regenerating that lockfile.
#
# The lockfile matters because `openmrs build` compiles the app shell from the CLI's own
# dependency tree. An unlocked `npm install -g` picked up postcss-selector-parser 7.2.0
# (2026-11-08), which double-escapes hashed CSS-module class names. Every app-shell module
# style stopped matching, and the patient chart's Actions menu no longer opened. The
# override in cli/package.json holds it at 7.1.8.
ARG SPA_CORE
COPY cli/package.json cli/package-lock.json /app/cli/
RUN set -eu; \
    [ -n "$SPA_CORE" ] || { echo "SPA_CORE build-arg is required (spa.core in distro.properties)" >&2; exit 2; }; \
    locked="$(node -p "require('/app/cli/package-lock.json').packages['node_modules/openmrs'].version")"; \
    [ "$locked" = "$SPA_CORE" ] || { echo "cli/package-lock.json locks openmrs ${locked}, but spa.core is ${SPA_CORE}. Set cli/package.json to ${SPA_CORE} and regenerate the lockfile." >&2; exit 2; }; \
    cd /app/cli && npm ci --no-audit --no-fund; \
    ln -s /app/cli/node_modules/.bin/openmrs /usr/local/bin/openmrs

# Framework 10.0.0 stores an extension slot without its attachedIds list when a mounted slot
# changes to a name that was never registered. The next session update then throws "undefined is
# not iterable". The home page does this when a user is logged out there (LE-635). This patches
# the installed package BEFORE `openmrs build` compiles it into the app shell, so the shell file
# gets a new content hash and browsers do not keep the cached one.
COPY patch-extension-slot-state.cjs /app/patch-extension-slot-state.cjs
RUN node /app/patch-extension-slot-state.cjs

# spa-assemble-config.json is GENERATED from distribution/distro.properties by
# scripts/build/generate-import-map.sh — do not hand-edit it.
COPY spa-assemble-config.json /app/spa-assemble-config.json

RUN openmrs assemble --manifest --mode config --config /app/spa-assemble-config.json --target /app/spa

# assemble downloads the frontend modules and writes the import map. It does NOT produce an
# app shell — no index.html, no bootstrap script — so an image built from assemble alone
# serves nginx's default welcome page at /openmrs/spa/ and nothing else. `build` generates
# the shell around the assembled import map.
#
# --spa-path and --api-url are baked in here because this nginx image serves static files
# and does not template index.html at runtime the way the community frontend image does:
# the SPA_PATH and API_URL environment variables in the compose files are inert against
# this image, and these two values are what actually take effect. They must stay in step
# with the gateway's routes (distribution/gateway/default.conf.template).
#
# SPA_CONFIG_URLS is the collected layer order (scripts/build/collect-frontend-config.sh
# writes it, build-distribution.sh passes it). It has to be baked in for the same reason:
# the app shell reads its config list from the HTML it was built with, so a config file
# that is only named in the compose environment is never fetched — the image ships every
# layer's configuration and applies none of it.
ARG SPA_CONFIG_URLS
RUN set -eu; \
    [ -n "${SPA_CONFIG_URLS}" ] || { echo "SPA_CONFIG_URLS build-arg is required" >&2; exit 2; }; \
    config_args=""; \
    for url in $(echo "${SPA_CONFIG_URLS}" | tr ',' ' '); do \
      config_args="${config_args} --config-url ${url}"; \
    done; \
    echo "config urls:${config_args}"; \
    openmrs build --target /app/spa --build-config /app/spa-assemble-config.json \
      --spa-path /openmrs/spa/ --api-url /openmrs/ --page-title LiberiaEMR ${config_args}

# Registration app 11.1.0 disables its button through Formik state, but two click events can
# enter onSubmit before React commits that state. The same patch hides server-generated
# identifiers while creating a patient, and ports skip logic (hideIf/hideIfAge) and radio coded
# person attributes from openmrs-esm-patient-management#2741 for the referral toggle (LE-223).
# The patch is pinned and asserts the exact compiled input, so an upstream release cannot
# silently receive an incompatible rewrite.
COPY patch-patient-registration.cjs /app/patch-patient-registration.cjs
RUN node /app/patch-patient-registration.cjs

# Orders app 12.3.4 swallows validation errors (like globalErrors and fieldErrors) when
# posting encounters and just says "Invalid Submission". This patch extracts detailed
# validation errors and displays them.
COPY patch-patient-orders.cjs /app/patch-patient-orders.cjs
RUN node /app/patch-patient-orders.cjs

# Orders and medications apps 12.3.4 stamp "now" orders with the browser's clock, so a device
# that runs fast gets "The encounter datetime should be before the current date." This patch
# leaves the time to the server. Runs after the orders patch above, whose -liberia1 directory
# it renames to -liberia2.
COPY patch-order-server-time.cjs /app/patch-order-server-time.cjs
RUN node /app/patch-order-server-time.cjs

# Vitals app 12.3.4 offers Edit and Delete on every row, and both act on the encounter the row comes
# from, such as a whole antenatal visit. The patch keeps them only on encounters the vitals form
# saved (LE-346).
COPY patch-vitals-row-actions.cjs /app/patch-vitals-row-actions.cjs
RUN node /app/patch-vitals-row-actions.cjs

# Billing app 1.3.1 adds up voided payments too, so a bill whose payment was cancelled cannot be paid
# again. The patch leaves them out of the bill page (LE-693).
COPY patch-billing-cancelled-payments.cjs /app/patch-billing-cancelled-payments.cjs
RUN node /app/patch-billing-cancelled-payments.cjs

# Dispensing 1.11.1 lists prescriptions through a generic encounter query and gates the
# Dispense button on a task privilege outside the module access matrix. The patch reads
# MedicationRequest, newest first and searchable by patient, and opens Dispense, the quantity and
# the formulation for Manage Pharmacy.
COPY patch-dispensing-pharmacy.cjs /app/patch-dispensing-pharmacy.cjs
RUN node /app/patch-dispensing-pharmacy.cjs

# Service queues app 11.1.0: the QueueFields component sets `queueLocation` default as
# `sessionLocation?.uuid ?? ''` in react-hook-form's `defaultValues`, but because
# `useSession()` resolves asynchronously the value is always undefined at first render
# and the field starts blank. This patch adds the missing `useEffect` that selects the
# session location once both the location UUID and the queue-location list are loaded.
COPY patch-service-queues-location.cjs /app/patch-service-queues-location.cjs
RUN node /app/patch-service-queues-location.cjs

# Service queues app 11.1.0 (still in 12.1.1): Serve always opens the chart summary. This
# patch adds a servePatientChartUrls config key (service concept UUID -> URL template) and
# makes Serve use it, falling back to the chart. Runs after the location patch above, whose
# -liberia1 directory it patches and renames to -liberia2 (LE-121).
COPY patch-service-queues-serve-redirect.cjs /app/patch-service-queues-serve-redirect.cjs
RUN node /app/patch-service-queues-serve-redirect.cjs

# Patient search app 11.1.0 has no ExtensionSlot where a custom app can add Remote Search
# (patients on the central server). This patch adds three slots - results (header dropdown,
# /search page, workspaces), toggle (Refine Search sidebar) and summary (/search heading) -
# and relabels the local heading to "LOCAL SEARCH - N MATCHES", in chunks 8383, 4959 and
# 5882. It asserts every anchor and fails the build if the pinned bundle changed.
# The app that fills those slots, esm-liberia-remote-search-app, is assembled with the other
# apps from the spa.frontendModules pin in distro.properties; it is not copied in here.
COPY patch-patient-search-remote.cjs /app/patch-patient-search-remote.cjs
RUN node /app/patch-patient-search-remote.cjs

# Form engine app 12.3.4 computes "Field is mandatory" for an empty required
# checkbox group, then drops those errors on the non-searchable CheckboxGroup.
# The patch forwards invalid/invalidText and warn/warnText. The anchor is unique
# in that bundle; a drifted minify fails the build.
COPY patch-form-engine-checkbox.cjs /app/patch-form-engine-checkbox.cjs
RUN node /app/patch-form-engine-checkbox.cjs

# Form engine app 12.3.4 passes the engine a new schema object on every render. The engine
# then reloads the form and hides sections from its initial values, so sections that an
# answer had opened disappear while the answer stays selected. The patch keeps the object
# while its content is the same. Runs after the checkbox patch above, whose -liberia1
# directory it renames to -liberia2.
COPY patch-form-engine-schema-identity.cjs /app/patch-form-engine-schema-identity.cjs
RUN node /app/patch-form-engine-schema-identity.cjs

# Form engine app 12.3.4 fills a blank answer in the first row of a repeating group with the
# answer of a later row, and a correction then changes that row's record (LE-650). The patch
# takes the rule of the newer library. Runs after the schema patch above, whose -liberia2
# directory it renames to -liberia3.
COPY patch-form-engine-repeat-rows.cjs /app/patch-form-engine-repeat-rows.cjs
RUN node /app/patch-form-engine-repeat-rows.cjs

# Form engine app 12.3.4 does not calculate the second and later rows of a reopened visit, and
# often loses them, so an Immunization visit with two vaccines could not be corrected (LE-663).
# The patch calculates each row, loads the answers once, and corrects how changed and removed
# rows are saved. Runs after the repeat-rows patch above, whose -liberia3 directory it renames
# to -liberia4.
COPY patch-form-engine-reopened-rows.cjs /app/patch-form-engine-reopened-rows.cjs
RUN node /app/patch-form-engine-reopened-rows.cjs

# Form engine app 12.3.4 does not send a value that was refused when it was entered and became valid
# when another field changed, although the form shows it and saves without an error (LE-675). It also
# loses answers entered while a check is still loading, and sends a new row that was removed. The
# patch makes the save send what the form shows, or refuse. Runs after the reopened-rows patch above,
# whose -liberia4 directory it renames to -liberia5.
COPY patch-form-engine-refused-values.cjs /app/patch-form-engine-refused-values.cjs
RUN node /app/patch-form-engine-refused-values.cjs

# Form engine app 12.3.4 saves 0 for a number that is typed and cleared (LE-676), and an answer inside
# a group after another answer has hidden its question (LE-677). The patch makes both no answer. Runs
# after the refused-values patch above, whose -liberia5 directory it renames to -liberia6.
COPY patch-form-engine-blank-answers.cjs /app/patch-form-engine-blank-answers.cjs
RUN node /app/patch-form-engine-blank-answers.cjs

# Form engine app 12.3.4 sends a visit date without a time as a moment in the browser's time zone, so on
# a computer in another zone than the server the visit can be saved a day early or late (LE-684). The
# patch sends the day that was picked. Runs after the blank-answers patch above, whose -liberia6
# directory it renames to -liberia7.
COPY patch-form-engine-visit-date.cjs /app/patch-form-engine-visit-date.cjs
RUN node /app/patch-form-engine-visit-date.cjs

# Programs, conditions, orders, medications, tests, chart, banner, tasks, appointments and dispensing
# apps send a date that is picked without a time as midnight in the browser's time zone, so a date picked
# in Nairobi is saved as the day before (LE-686). The patch sends and shows the day that was picked. Runs
# after every other patch of these apps, because it takes their last -liberiaN directory.
COPY patch-picked-dates.cjs /app/patch-picked-dates.cjs
RUN node /app/patch-picked-dates.cjs

# ---------------------------------------------------------------------------
# Stage 2 — runtime configuration + branding
# ---------------------------------------------------------------------------
FROM nginx:1.30-alpine

ARG LIBERIAEMR_VERSION=1.0.0-SNAPSHOT
LABEL org.opencontainers.image.title="LiberiaEMR Frontend" \
      org.opencontainers.image.version="${LIBERIAEMR_VERSION}" \
      org.opencontainers.image.vendor="Ministry of Health, Republic of Liberia"

# Served UNDER /openmrs/spa/, matching --spa-path above and the location blocks in
# default.conf.template. At the document root instead, every one of those blocks misses: nginx falls
# back to its own welcome page and the config directory 404s.
COPY --from=assemble /app/spa/ /usr/share/nginx/html/openmrs/spa/

# Frontend runtime configuration collected from every content package's
# configuration/frontend_configuration/ by scripts/build/collect-frontend-config.sh.
#
# Copying these files is NOT enough: each one must also be listed in SPA_CONFIG_URLS
# (spa.configUrls) or O3 will silently ignore it. See IMPLEMENTATION.md §7 and the
# SPA_CONFIG_URLS value in distribution/compose/facility/docker-compose.yml.
COPY config/ /usr/share/nginx/html/openmrs/spa/config/

# Liberia MOH branding assets referenced from the site package frontend config.
COPY branding/ /usr/share/nginx/html/openmrs/spa/branding/

# Rendered at start-up by the stock nginx entrypoint, as in the gateway image. The filter keeps
# envsubst to our own variable, so that $uri and the like stay in the configuration.
COPY default.conf.template /etc/nginx/templates/default.conf.template
COPY snippets/ /etc/nginx/snippets/
ENV NGINX_ENVSUBST_FILTER=^VACCINES_ON_ESTIMATED_AGE

# An interim clinical rule, off unless a server switches it on (LE-685). Do not change this default
# before the clinical team confirms it: docs/metadata-specs/estimated-birth-date-vaccines.md.
ENV VACCINES_ON_ESTIMATED_AGE=false
