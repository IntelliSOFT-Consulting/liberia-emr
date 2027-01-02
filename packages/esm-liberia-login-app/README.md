# esm-liberia-login-app

**Build class: Custom Build** (IMPLEMENTATION.md §3).

LiberiaEMR's login module. It **replaces** the core `@openmrs/esm-login-app` rather than
sitting beside it: in `distribution/distro.properties` the core pin is commented out and
this one takes its place.

```properties
# spa.frontendModules.@openmrs/esm-login-app=10.0.0
spa.frontendModules.@liberiaemr/esm-liberia-login-app=10.0.0
```

It renders the loading page, the login page and the location picker, as the core app does,
and adds a self-service **forgot / reset password** flow backed by `modules/liberiaemr`.

## What it adds over core

| Route | Does |
| --- | --- |
| `login/forgot-password` | Takes an email address, rejects a malformed one locally, and `POST`s `{"email"}` to `/ws/liberiaemr/passwordReset/request`. A successful request always answers "If an account exists with that email, a reset link has been sent."; a failed one shows an error. Reached from the **Forgot password?** link under the login button. |
| `login/reset-password?token=…` | The page the emailed link opens (the backend builds it as `LIBERIAEMR_FRONTEND_URL` + `/login/reset-password?token=…`). `POST`s `{"token", "newPassword"}` to `/ws/liberiaemr/passwordReset/confirm`. With no token, or one the backend rejects, it offers a new link. |
| `login/reset-success` | Confirmation, with a link back to login. |

For a user with an authenticator app, `login` asks for its code after the password (see
[below](#a-code-after-the-password)).

Before submitting, the reset page requires the new password to be at least 13 characters with
an upper-case letter, a lower-case letter and a digit, and to match its confirmation. The
backend applies the OpenMRS password rules again on `/confirm`.

Both endpoints are anonymous; SMTP set-up, token lifetime, how a user is matched (the core
`users.email` column) and the anti-enumeration rules are in
[`modules/liberiaemr/README.md`](../../modules/liberiaemr/README.md). Without that module and
a configured relay the pages render but no mail is sent.

## A password that must be changed

A user who must change the password (`forcePassword` in the user properties of the session) is asked to at sign-in, on
the page `change-password`. Any other address of the app leads there too, until the password is changed. The page names
the rules, shows the server's message when it refuses a password, offers to log out, and ends the session after the idle
time. Afterwards the user goes where a sign-in goes: to the location page, or to the page asked for.

- Offline, a page that is open stays, and the change waits for the connection.
- When the password was changed in another window, the page goes on by itself as soon as it is used again.
- With a server that keeps the mark after the change, the user is asked once for each sign-in.
- The page asks whatever the server's setting is. The server refuses other requests until the change only when
  `liberiaemr.passwordChange.enforced` is `true` ([module README](../../modules/liberiaemr/README.md#a-password-that-must-be-changed)).

### The age of a password

The server tells in the session when a password is too old (`passwordTooOld`) or will be soon (`passwordDaysLeft`); see the
[module README](../../modules/liberiaemr/README.md#the-age-of-a-password-and-the-last-passwords). The page then says that the
password is too old. Before that, `password-notice` shows one message on the first page after signing in, with a button that
opens the change. It goes away by itself and comes again only at the next sign-in. When one of the last passwords is chosen,
the change page, the dialog and the reset page show the server's reason.

## Characters in a password

The forms refuse a colon, as the server does
([module README](../../modules/liberiaemr/README.md#a-colon-in-a-password)). Every other character can be used. The
framework encodes the sign-in with `btoa`, which does not send UTF-8, so the login page prepares both values first
(`asUtf8` in `src/login.resource.ts`). `sign-in-characters.test.ts` runs the framework's own function and fails when an
upgrade changes that; `asUtf8` then has to go.

## Where it is mounted

Pages (all rendered by one `root` router): `login`, `login/confirm`, `login/location`,
`logout`, `change-password`, `two-factor-auth`, plus the three above.

| Extension | Slot |
| --- | --- |
| `location-picker` | `location-picker` |
| `logout-button` | `user-panel-bottom-slot` |
| `password-changer` | `user-panel-slot` |
| `second-step-link` | `user-panel-slot` (online only; only when the server says that it can be set up) |
| `location-changer` | `top-nav-info-slot` |
| `session-idle-watcher` | `top-nav-info-slot` (no visible UI; human-idle logout) |
| `password-notice` | `top-nav-info-slot` (the notice before a password ends) |

Modals: `change-password-modal`, `totp-enrollment-modal`.

`session-idle-watcher` renders nothing. It stays mounted with the top navigation while the
user is signed in, and after the configured human-idle period it calls `performLogout()`
(`DELETE /ws/rest/v1/session`) and returns to the login page. Fetch and XHR do not reset
it. Activity in any tab updates one `localStorage` timestamp, `liberiaemr.lastHumanActivityAt`.
A successful sign-in updates it too, so a timestamp left by an earlier session does not end the new one.
Signing out in one tab removes it, and the other tabs then sign out too.

### A code after the password

Off unless the server has `liberiaemr.secondStep.enabled` (LE-712,
[how it works](../../modules/liberiaemr/README.md#a-code-after-the-password)). This app has no setting of its own for it: the
session tells in `secondStep` what to show.

- **Setting it up**: user menu, Two-Factor Authentication. The page shows a QR code and the key to type, asks for one code,
  and then shows the recovery codes once. The same page is for another phone and for new recovery codes.
- **A role that must have it**: after the password, and after a new password if one is asked for, every address leads to this
  page until it is set up. Then the sign-in goes on with the location.
- **Signing in**: when the server asks for the code, the login page shows a field for it, and keeps the password in memory until
  the code is right or the user goes back. Each refusal has its own text. The one for a code of another time shows the time of the server.

### A fresh page after signing out

The page is loaded again after signing out, so the app starts fresh (`src/fresh-page`). The login page
does this for every way of signing out: the Logout button, the idle timeout, a session that ended on the
server, and another tab. It keeps the address, its query and the history state.

- It asks the server first. If the server does not answer, or the same user is still signed in, the page stays.
- If somebody has already started to type, the page stays too, and the next page after the sign-in is loaded in full.
- A page that was just loaded remembers no user, so it does not load itself again.
- A page that the browser kept in memory and brings back (its Back button) is checked in the same way.
- When another user has signed in from another tab, an open page goes to the start page instead of its address.
- With an `oauth2` or `custom` provider the login page does nothing extra: the provider's page is loaded in full.

### The page after signing in

After signing in, a user goes to the page they asked for, or to the start page (`src/return-address`).

- After the idle time or an ended session, the page that was open is for the same user. Another user starts at the
  start page.
- A link or a bookmark that a visitor opens before signing in is opened after the sign-in.
- After logging out, everybody starts at the start page, in every tab.
- Only pages under `/openmrs/spa` are opened, and never those of signing in and out.

The page asked for stays in the history entry of the login or location page, together with the uuid of its user, so each
tab has its own and it outlives loading the page again. `sessionStorage` (`liberiaemr.tabUser`) holds the uuid of the
last user of a tab until the login page has noted it, and `localStorage` (`liberiaemr.loggedOutUser`) that of the user
who logged out last. When the browser cannot tell who asked for a page, the user starts at the start page.

## Configuration

The config key is **`@liberiaemr/esm-liberia-login-app`**, not `@openmrs/esm-login-app`.
Content packages still configure `@openmrs/esm-login-app` (`content-common` `config-core.json`,
both site `config-site.json` files), which this module does not read.

| Key | Default | |
| --- | --- | --- |
| `provider.type` | `basic` | `basic`, `oauth2` or `custom` |
| `provider.loginUrl` | `${openmrsSpaBase}/login` | Must be changed for `oauth2` / `custom` |
| `chooseLocation.enabled` | `true` | Show the location picker after login |
| `chooseLocation.numberToShow` | `8` | |
| `chooseLocation.locationsPerRequest` | `50` | |
| `chooseLocation.useLoginLocationTag` | `true` | Only `Login Location`-tagged locations |
| `chooseLocation.locationTag` | `''` | Non-empty turns the picker into the **facility switcher** (below) over this tag. Overrides `useLoginLocationTag` |
| `chooseLocation.mflCodeAttributeTypeUuid` | `3118cabe-…-86234deb9b1b` | The `MFL Code` location attribute type (ADR 0009) |
| `links.loginSuccess` | `${openmrsSpaBase}/home` | |
| `logo.src` / `logo.alt` | `''` / `Logo` | Empty `src` uses the OpenMRS logo |
| `footer.additionalLogos` | `[]` | `{src, alt}` entries |
| `showPasswordOnSeparateScreen` | `true` | |
| `session.idleTimeoutMinutes` | `10` | Minutes of human inactivity before logout. Unit: minutes, not milliseconds. Above 10 is clamped to 10. Missing or invalid becomes 10. A shorter positive value is honored. The built config is a string such as `"10"`. While the person is active the watcher also refreshes the server session at most once a minute, so a long form does not outlive the 10-minute servlet session. |
| `background.image` / `background.color` | `''` / `''` | The image wins if both are set |
| `announcements` | `[]` | `{title, text, kind}` banners above the form |
| `twoFactorAuth.dashboardTitle` | `{key: twoFactorAuth, value: Two-Factor Authentication}` | |

### Facility switcher (central)

At central, users move between about 1,000 MFL facilities (ADR 0009 decision 6, LE-324). With
`chooseLocation.locationTag` set to `Health Facility`, the picker:

- lists every location with that tag;
- searches the name **or the MFL code**;
- narrows by county, then district;
- shows each facility's district and code, so facilities that share a name can be told apart.

MFL facilities carry no `Login Location` tag, so the stock picker cannot list them.

Neither the REST nor the FHIR location search matches on an attribute. So the switcher fetches
the tagged list once per session and filters it in the browser:
- it uses a slim REST representation (the name, the parent and grandparent names, and the
  attribute values);
- it fetches pages of 100, the REST maximum: the first page asks for `totalCount`, and the
  remaining pages are fetched in parallel;
- the list is sorted by name and cached with SWR.

The list shows at most `locationsPerRequest` rows and asks the user to refine the search to see
more.

It is off by default. With `locationTag` empty, the picker is the framework `LocationPicker`
exactly as before. It belongs only in central's frontend configuration, which now exists: the
`content-central` package and its `config-central.json` (ADR 0011, LE-359), which sets
`"locationTag": "Health Facility"` under `@liberiaemr/esm-liberia-login-app` → `chooseLocation`.

## Development

```bash
yarn install
yarn start        # openmrs develop, default backend
yarn test         # vitest, TZ=UTC
yarn typescript
yarn lint         # eslint src
yarn build
```

`start:dev` and `start:local` (port 8081, backend `localhost:8080`) pass
`../../distribution/frontend/config/config-*.json`, a directory that does not exist; the
config files live under `content-packages/*/configuration/frontend_configuration/`.

Tests live beside the code (`*.test.tsx`). None yet cover the forgot page.

## Build and publish

- **CI gate** (`ci.yml`, job `frontend`): `yarn install --frozen-lockfile`, `yarn test`,
  `yarn build` on every PR.
- **`packages.yml`**: lint, `tsc` and build on changes to `packages/**`; publishes
  `10.0.0-pre.<run>` to npm tag `next` on a merge to `main`, and the release tag to `latest`
  on a GitHub release. See [`packages/README.md`](../README.md#ci-and-publishing).
- **Pin**: `spa.frontendModules.@liberiaemr/esm-liberia-login-app` in
  `distribution/distro.properties`. Publishing does not change it. The human-idle watcher
  is not in the pinned `10.0.0-pre.143` build. After `packages.yml` publishes
  `10.0.0-pre.<run>` from `main`, re-pin to that exact version. Do not invent the run number.
