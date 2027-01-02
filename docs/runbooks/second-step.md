# Runbook — a code after the password

> ⚠ **Not yet rehearsed on a server.** The steps are tested in CI on a throwaway stack (`qa/e2e/cypress/e2e/SecondStep.cy.ts`).

Users can protect their account with an authenticator app on their phone. After the password they enter the code that the
app shows, which changes every 30 seconds (LE-712). It is **off** as shipped. Neither the phone nor the server needs the
internet. Both need the right time.

| Setting | As shipped | |
| --- | --- | --- |
| `liberiaemr.secondStep.enabled` | `false` | `true`: users can set it up, and who has done so is asked for the code |
| `liberiaemr.secondStep.roles` | empty | names of roles, divided by commas, that must have it |

## 1. Turn it on

1. **Check the login app.** It must be newer than `10.0.0-pre.528`: that one has no field for the code, so nobody with a
   second step could sign in. The server has the right one when this finds something:

   ```bash
   curl -sS https://<server>/openmrs/spa/routes.registry.json | grep -o second-step-link
   ```
2. **Make the key** of this server. It encrypts what the phones and the server share. Every server has its own:

   ```bash
   openssl rand -base64 32
   ```

   Put it in `facility.env` (or `central.env`) as `LIBERIAEMR_SECOND_STEP_KEY`. Or store it in a file, mount it read-only
   into the backend, and give its path there as `LIBERIAEMR_SECOND_STEP_KEY_FILE`. Recreate the backend afterwards.
   Keep a copy in the MOH secret store, apart from the database backup: who has both can make the codes.
3. **Check the clock** of the server with `timedatectl`. It must say that it is synchronised. Codes are taken when the
   clocks of phone and server differ by up to one minute.
4. **Have two administrators** who can sign in. Each can then help the other.
5. **Turn it on**, as an administrator with Manage Global Properties. `curl` asks for the password:

   ```bash
   curl -sS -u '<user name>' -H 'Content-Type: application/json' -d '{"value": "true"}' \
     https://<server>/openmrs/ws/rest/v1/systemsetting/liberiaemr.secondStep.enabled
   ```

Nothing changes for a user who has not set it up. Do not set it up for an account that a
[service signs in with](deploy.md#password-age): a service cannot enter a code.

**Roles that must have it.** Turn it on first, and give these users a few days to set it up. Then name the roles with the same call
on `liberiaemr.secondStep.roles`, for example `{"value": "Systems Administrator, Facility in-charge"}`:

- Who has such a role, also through another one, is led to the page of section 2 at the next sign-in, and is served nothing
  else until it is set up. Work that is under way goes on.
- Each of these users needs a phone with the app at that sign-in. Check this before you name the role.
- **Name the accounts of services first** in `liberiaemr.password.serviceAccounts` ([how to find them](deploy.md#password-age)).
  They are left out. Any other program with such a role gets `403` with the code `liberiaemr.secondStepRequired`, and the
  backend log names the user once.
- Without the key of step 2 nobody has to set it up, and the backend log says that the key is missing.

- **Check the names.** They are those that `SELECT role FROM role ORDER BY role;` lists; small and capital letters do not matter. After
  the next sign-in of anybody, look for `names what is no role` in the backend log. Such a name holds for nobody, so
  correct it. Then sign in as a user of each role.

**Sessions that are open go on.** Turning it on, naming a role and setting up a phone all count from the next sign-in, and do not end
other sessions of the user. They end when the user logs out, or after ten minutes without use. To end them all at once, recreate the backend
container (`docker compose ... up -d --force-recreate backend`).

The content packages leave both settings alone, so an upgrade keeps them.

## 2. Set it up, as a user

User menu, **Two-Factor Authentication**, **Set up**. Enter the password, scan the picture with the app, or type the key, and enter the code
that the app shows. Then write down the ten recovery codes, each of four groups of four. They are shown once. Each takes the place of a code once, for
example when the phone is at home. New ones can be made on the same page with a code, and the earlier ones then end.

After five wrong passwords the session ends. To use another phone, choose **Use another phone** and enter a code of the present one, or a recovery code.

## 3. What the sign-in page says

| Text | What to do |
| --- | --- |
| "This code is not right" | Enter the code of the right account in the app |
| "This code was right at another time" | Wait for the next code. If that is refused too, compare the time in the text with the phone, and set the wrong clock |
| "This code was used already" | Wait for the next code. Each works once |
| "Too many wrong codes" | Wait as long as it says: five minutes after five wrong codes, then twice as long each time |
| "The server cannot check codes at the moment" | Enter a recovery code. See [section 6](#6-the-key-is-lost-or-a-restore-without-it) |

A program that signs in with an account that has a second step sends the code in the header `X-Totp-Code`. The password
alone is refused, on REST and FHIR too. The older login page has no field for the code, so such a user signs in at
`/openmrs/spa/login`.

## 4. A user has lost the phone

1. A recovery code opens the account. Then choose **Use another phone**.
2. Without one, an administrator takes the second step away. First make sure, in person or by a number you know, that it
   is this user who asks. The administrator needs Edit Users and every privilege that the account has, and cannot do it for
   their own account:

   ```bash
   curl -sS -u '<user name>' 'https://<server>/openmrs/ws/rest/v1/user?q=<user who asks>&v=custom:(uuid,username)'
   curl -sS -u '<user name>' -X DELETE -w '%{http_code}\n' https://<server>/openmrs/ws/rest/v1/liberiaemr/secondstep/<uuid>
   ```

   An administrator who has a second step adds `-H 'X-Totp-Code: <code>'`, with another code for each call. `204` means done,
   `404` that the account had none, and `403` that you may not. The password stays as it is. The audit log records who did it
   for whom (`SecondStepReset`).
3. The user signs in with the password and sets up the new phone.

## 5. The only administrator has lost the phone

With a recovery code, go on as in section 4. Without one, take the second step away in the database, on the server itself.
Find the account:

```sql
SELECT u.system_id, u.username, s.date_enrolled FROM liberiaemr_second_step s JOIN users u ON u.user_id = s.user_id;
```

Take it away. The recovery codes go with it:

```sql
DELETE s FROM liberiaemr_second_step s JOIN users u ON u.user_id = s.user_id WHERE u.system_id = '<system id>';
SELECT ROW_COUNT() AS accounts;
```

`accounts` must be `1`. Nothing has to be restarted. Sign in with the password, and set it up again. The audit log does not see
this, so record by hand who did it, when and why.

## 6. The key is lost, or a restore without it

The secrets in the database can be read only with the key of the server that made them. After a restore
([backup-restore.md](backup-restore.md)) set the same key as before. With another key, or none:

- the codes of the phones are refused with "The server cannot check codes at the moment", and the backend log says
  `cannot be read with the key of this server`;
- recovery codes still work;
- users without a second step notice nothing.

If the key cannot be found, set a new one and take the second step away from everybody, as in section 5 without the `WHERE`
part. Everybody signs in with the password and sets it up again. Do the same when somebody else may have seen the key.

## 7. Turn it off

Set `liberiaemr.secondStep.enabled` to `false` with the call of section 1. The password alone is then enough for
everybody. What users have set up is kept, and counts again when it is turned on.

**Every sign-in is answered with `503`.** It is on, and the server cannot ask for the code, or the database does not say whether it
is on. The backend log says `The second step of signing in is on, and cannot be asked for`. If the database answers, the OpenMRS
authentication module is missing or did not start, or somebody has set another `authentication.scheme`. Turn it off in the database, and restart the backend:

```sql
UPDATE global_property SET property_value = 'false' WHERE property = 'liberiaemr.secondStep.enabled';
```

The same statement helps when a role must have it and nobody of that role has a phone at hand.

## What is kept where

| | |
| --- | --- |
| Secret of the phone | `liberiaemr_second_step`, encrypted (AES-GCM) |
| Recovery codes, and the codes used last | salted hashes, in `liberiaemr_recovery_code` and `liberiaemr_second_step` |
| Key | only in the settings of the server, never in the database |

Neither secrets nor codes are written to the log or the audit log. Both tables stay on the server: they are not synchronised,
and no export or REST resource reads them. They are in the database backup.
