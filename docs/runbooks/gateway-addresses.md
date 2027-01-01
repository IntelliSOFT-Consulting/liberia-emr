# Runbook: the addresses that the gateway passes on

For the administrator of a facility server or the central server, and for developers who add a
component.

The gateway passes on only the addresses that the system needs. Any other address under `/openmrs/`
is answered with `404 Not Found` by the gateway. This is the setting `LEGACY_ADMIN_UI=false`, the
default (MOH ICT SOP control [D5](../security/moh-ict-sop-mapping.md)).

**Rehearsal status:** the list is tested in CI, against a stub and against a running server. Sections 3
and 4 have not been tried on a server yet.

## 1. The list

| Address | What needs it |
| --- | --- |
| `/openmrs/spa/…` | The application: pages, apps, configuration, icons |
| `/openmrs`, `/openmrs/` | Open the application |
| `/openmrs/ws/rest/v1/…` | Every app: sign-in, sign-out, password change, records, attachments, printed documents, forms, reports and their downloads, laboratory, stock, billing, queues, settings, the module list. A facility also asks central here |
| `/openmrs/ws/fhir2/R4`, `/openmrs/ws/fhir2/R4/…` | Every app that reads or writes FHIR |
| `/openmrs/ws/liberiaemr/passwordReset/request` and `/confirm` | "Forgot password" on the login page |
| `/openmrs/module/addresshierarchy/ajax/getOrderedAddressHierarchyLevels.form`, `getChildAddressHierarchyEntries.form`, `getPossibleFullAddresses.form` | The address fields of the registration form |
| `/openmrs/health/started` | The deploy checks |
| `/sync/broker/…` | Sync from a facility to central |

Two rules apply to all of them, except the application itself:

- A path does not contain `;`, `%`, a backslash or a control character, encoded or not. A query may.
- Under `/openmrs/ws/`, no part of the path ends in `.form`, `.htm`, `.portlet` or `.field`.

Passing an address on does not decide who may use it. The backend does: see "REST addresses" in
[module-access-enforcement.md](../security/module-access-enforcement.md).

The configuration is in [`distribution/gateway/`](../../distribution/gateway/), in
`snippets/legacy-admin-false.conf`. Facility and central run the same image, with the same list.

Checks inside the stack do not go through the gateway and are not affected: the backend health check, the
[module check](module-check.md), and commands run with `docker compose exec backend`.

## 2. Administration without the older pages

| Task | Where |
| --- | --- |
| Users and roles | REST: `/ws/rest/v1/user`, `/ws/rest/v1/role`. The steps are in [audit-log.md](audit-log.md) §1 |
| A user's password | The user: "Change password" in the user menu, or "Forgot password". An administrator: `POST /ws/rest/v1/password/<user uuid>` |
| Settings | REST: `/ws/rest/v1/systemsetting` |
| Which modules run | REST: `/ws/rest/v1/module`. Modules change with a release, never on the server |
| Forms, concepts, locations, other metadata | The content packages, and a release |
| Address hierarchy, identifier sources, billing and stock settings | The content packages, or the app concerned |
| Reports | Reports in the application |
| Audit log | [audit-log.md](audit-log.md) |
| Scheduled tasks | No page in the application. See section 3 |

## 3. If an administrator needs an older page

Do this only when section 2 has no way, and only for the time of the task.

In the commands, `dc` stands for this, in the directory of the stack:

```bash
# facility: distribution/compose/facility; add --profile sync if it syncs
dc() { docker compose --env-file ../../env/facility.env "$@"; }
# central: distribution/compose/central
dc() { docker compose --env-file ../../env/central.env "$@"; }
```

1. Choose a time when the server is not in clinical use, and write down who asked, why, and when.
2. Switch it on, for the gateway alone. The backend is not restarted:

   ```bash
   LEGACY_ADMIN_UI=true dc up -d --no-deps gateway
   ```

   Set it on the command line as here, never in the env file.
3. Do the task.
4. **Switch it off again**, and check it:

   ```bash
   dc up -d --no-deps gateway
   ../../../qa/gateway/check-login-redirect.sh --base-url https://<host> --admin-ui off
   ```

The switch is for the whole server, not for one person. A server in clinical use keeps it off.

## 4. If something stopped working after an upgrade

A page or a button that worked before, and now fails with `404`:

1. Find the address. In the browser's developer tools, open Network and repeat the action. On the server:
   `dc logs gateway | grep ' 404 '`.
2. If the address is on the list above, and neither of the two rules under the list refuses it, the gateway is
   not the cause: the backend answered. The gateway's own 404 is a short page that names nginx.
3. If it is not on the list, go back to the gateway image of the previous release. Only the gateway
   changes: no data, no backend restart, and it takes seconds:

   ```bash
   LIBERIAEMR_VERSION=<previous version> dc up -d --no-deps gateway
   ```

   Until step 4 is done, the server passes on more addresses than this list. Keep that time short.
4. Report the address and the page it was used on, so that it is added in the next release. Then run
   `dc up -d --no-deps gateway` with that release.

## 5. Adding an address

1. Name what uses it. Prefer a REST address: those are passed on already.
2. Add the narrowest `location` that serves the use to `snippets/legacy-admin-false.conf`: an exact match
   where there is one address, and never a whole directory such as `/openmrs/module/`, `/openmrs/ms/` or
   `/openmrs/moduleResources/`. The rules are at the top of that file. The two rules under the list in section 1
   come first: an address that they refuse stays refused. Do not loosen them; use another address.
3. Add it to `NEEDED` in [`qa/gateway/verify-addresses.sh`](../../qa/gateway/verify-addresses.sh), and run it:

   ```bash
   qa/gateway/verify-addresses.sh --gateway-image <image>
   qa/gateway/verify-addresses.sh --nginx "$(command -v nginx)"    # without docker
   ```

4. Add a row to section 1. A change here needs a second reviewer ([CONTRIBUTING](../../CONTRIBUTING.md)).
