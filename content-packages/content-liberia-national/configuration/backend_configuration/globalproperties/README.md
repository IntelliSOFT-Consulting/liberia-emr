# National global properties — coverage of the MOH ICT SOP controls

`gp-security.xml` and `gp-audit.xml` carry the controls that OpenMRS core exposes as
global properties. **Not every contractual control is a global property**, and pretending
otherwise by inventing property names that the platform ignores would produce a
configuration that looks compliant and enforces nothing.

The table below is the honest mapping. Anything marked **NOT a GP** is tracked in
[docs/security/moh-ict-sop-mapping.md](../../../../../docs/security/moh-ict-sop-mapping.md)
and must be closed before go-live sign-off.

| SOP control | Baseline | Where it is enforced |
| --- | --- | --- |
| Password minimum length | 13 chars | `gp-security.xml` → `security.passwordMinimumLength` |
| Password complexity | upper+lower+digit+non-digit | `gp-security.xml` |
| Lockout after failed attempts | 5 attempts | `gp-security.xml` → `security.allowedFailedLoginsBeforeLockout=4`; recovery: `security.unlockAccountWaitingTime=5` minutes |
| Audit logging enabled | all clinical + admin actions | `gp-audit.xml`, read by the auditlog module that `distribution/backend/Dockerfile` builds from the commit pinned in `distro.properties` |
| Audit log retention | ≥ 3 months | The module never purges `auditlog_audit_log`; backup policy in `docs/runbooks/` |
| Audit logs readable only by ICT Unit | — | `ICT Auditor` role in `roles/roles-national.csv`; no clinical privileges attached (`Get People` only so O3 signs the user in). Read in the **Audit log** page, `docs/runbooks/audit-log.md` |
| **Password expiry — 90 days** | 90 days | **NOT a GP.** Requires an authentication-module policy or an external IdP. See ADR 0004. |
| **No reuse of last 3 passwords** | history = 3 | **NOT a GP.** Same as above. |
| **Session timeout — 10 minutes** | 10 min of human inactivity | **NOT a core GP.** Do not add one. Client: the human-idle watcher in `@liberiaemr/esm-liberia-login-app` (`session.idleTimeoutMinutes`, from `var.security.session.timeout-minutes`). Server: Tomcat `conf/web.xml` `<session-timeout>10</session-timeout>`. OpenMRS 2.8.8 does not set one; the image build fails if it starts to. The gateway does not enforce this. See `docs/security/moh-ict-sop-mapping.md`. |
| TLS for facility↔cloud sync | TLS 1.2+ | `distribution/gateway/default.conf.template` |
| Encrypted backups | — | `docs/runbooks/backup-restore.md` |

OpenMRS **2.8.8** locks when `attempts > allowedFailedLoginCount`: **4 locks on
failure 5**; changing it to 5 delays lockout until failure 6. The threshold is resolved
from `var.security.login.allowed-failures-before-lockout` during packaging. Recovery is
`security.unlockAccountWaitingTime=5` minutes after the latest authentication attempt
while the account is still locked. A retry before that interval expires sets
`lockoutTimestamp` to now and starts the five minutes again. See
[deploy.md](../../../../../docs/runbooks/deploy.md) and the
[verification record](../../../../../docs/security/account-lockout-verification.md).

`security.loginAttemptsBeforeLockout` is not read by this core lockout mechanism.
Removing it from the shipped XML does not delete a historical database row; that row
stays inert for lockout. `security.validTime` is a different property that core does
read: password-reset activation-key validity in milliseconds
(`UserServiceImpl.getValidTime()`), shipped as `300000` (5 minutes). It is not lockout
duration. Shipping it explicitly keeps a clean install from falling back to core's
600000 ms default while an upgraded database keeps an older row. Initializer 2.12.0
updates an existing property when the XML changes and creates it when it is absent.

Do not "resolve" a **NOT a GP** row by adding a plausible-looking property name to a CSV.
Initializer will load it, OpenMRS will ignore it, and the control will silently not exist.

## Sensitive values

`gp-sensitive-values.xml` has the national switch and the national rules of
[ADR 0016](../../../../../docs/adr/0016-sensitive-values.md). **The rules are an example for the trial, not
an approved list.**

- A site changes the switch with `liberiaemr.sensitiveValues.enabled.site`, and adds rules with
  `liberiaemr.sensitiveValues.rules.<site>`, for example `rules.careysburg`. Both go in a file named after the
  site, such as `gp-sensitive-values-careysburg.xml`: the image keeps one of two files with the same name.
- Never set another layer's property. Initializer writes each changed file over the database, so the file that
  changed last would win, not the site.
- Never ship `liberiaemr.sensitiveValues.enabled` or `liberiaemr.sensitiveValues.revealMinutes`. They belong to
  the administrator.
- Do not list a general answer, such as *Positive*, by itself. It would hide that answer to every question. List
  the question.

`scripts/validate/sensitive-values.sh` checks this.
