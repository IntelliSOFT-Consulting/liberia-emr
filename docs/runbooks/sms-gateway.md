# Runbook: the SMS gateway

For the MOH ICT Unit. How to choose an SMS provider, set it up, test it and switch it off. The decision
behind it is [ADR 0017](../adr/0017-sms-gateway.md).

**Rehearsal status:** ⚠ not yet rehearsed. The gateway is tested against stand-ins of the providers. No real
account has been used, and no real message has been sent.

The gateway is **off** as shipped, and so is the job that sends appointment reminders. Turning on the gateway alone
sends nothing but the test message in section 5. Section 9 is about the reminders.

In the commands, `dc` stands for this, in the directory of the stack:

```bash
# facility: distribution/compose/facility; add --profile sync if it syncs
dc() { docker compose --env-file ../../env/facility.env "$@"; }
# central: distribution/compose/central
dc() { docker compose --env-file ../../env/central.env "$@"; }
```

## 1. Choose a provider

| `liberiaemr.sms.provider` | Account (`LIBERIAEMR_SMS_USERNAME`) | Secret | Allowed host | Sender name |
| --- | --- | --- | --- | --- |
| `orange` | Client ID of the application | Client secret | `api.orange.com` | Optional. Up to 11 letters, digits and spaces, only after Orange has approved it |
| `africastalking` | The app's username | API key | `api.africastalking.com` | As approved for the account |
| `twilio` | Account SID (`AC…`) | Auth token | `api.twilio.com` | Required: a number or name of the account, or a messaging service (`MG…`) |
| `infobip` | Not used | API key | The account's own address, from its portal. Also set `liberiaemr.sms.baseUrl` | Required |
| `http` | As the template uses it | As the template uses it | The provider's | As the provider requires |
| `log` | – | – | – | – |

`log` accepts every message and **sends none**. It is for development and CI. Never leave it on a server that
is meant to send: its records say "accepted".

Before signing up, ask the provider:

- Does it reach every operator in Liberia? Orange's [terms for Liberia](https://developer.orange.com/apis/sms-liberia/terms-and-conditions) say that it does.
- What does a message cost, in which currency, and what happens when the credit runs out? A text of more than
  160 plain characters, or 70 with other characters, usually costs two messages or more.
- How is a sender name registered, how long does it take, and what is needed from the MOH?
- Where are messages stored, and for how long? The provider sees each number and text.
- When may messages be sent? Orange's terms for Liberia allow none between 22:00 and 06:00 unless the
  recipient asked for it. They also name a limit of three SMS a day: **ask Orange what it applies to**. The reminder job never
  sends at night. Nothing enforces the other limit.

Prices are not given here, because they change and none was confirmed.

### What was checked

Checked in December 2026 and January 2027 against the providers' own documentation, or their published
source where the pages could not be opened. Nothing was checked with a real account.

| Provider | Confirmed | Not confirmed |
| --- | --- | --- |
| Orange ([getting started](https://developer.orange.com/apis/sms/getting-started)) | Token, send request, Liberia's sender number 2310000, 201 answer with `resourceURL`, 401 when a token ran out, 400 for a sender name not approved, 5 messages a second, contracts (balance) | The error codes inside a 400 or 403, and the answer when the credit is used up |
| Africa's Talking ([Node.js SDK 0.8.4](https://github.com/AfricasTalkingLtd/africastalking-node.js), help centre) | Address, `apiKey` header, form fields, 201, the answer's shape, status code 101 | Its documentation pages could not be opened. All other status codes come from a third party. There is also a newer address, `/version1/messaging/bulk`, which the SDK does not use; ask if the older one stays |
| Twilio ([OpenAPI description](https://github.com/twilio/twilio-oai), error 20429) | Address, basic auth, form fields, 201 with `sid` and `status`, balance, 429 is safe to repeat | Whether Liberia accepts a name as sender |
| Infobip ([quickstart](https://www.infobip.com/docs/developer-resources/quickstart), Java client, status codes, error handling) | Address, `App` header, JSON, `messageId`, status groups, both error formats, 429 | Whether a repeated `messageId` is refused without a setting on the account |

## 2. Put the account on the server

1. Write the secret to a file that only the backend can read:

   ```bash
   sudo install -d -m 0755 /etc/liberiaemr/secrets
   sudo install -m 0400 -o 1001 -g 1001 /dev/null /etc/liberiaemr/secrets/sms-secret
   sudo sh -c 'cat > /etc/liberiaemr/secrets/sms-secret'   # paste, then Ctrl-D
   ```

2. In the env file, here for Orange:

   ```bash
   LIBERIAEMR_SMS_USERNAME=<the client id>
   LIBERIAEMR_SMS_SECRET=
   LIBERIAEMR_SMS_SECRET_HOST_FILE=/etc/liberiaemr/secrets/sms-secret
   LIBERIAEMR_SMS_SECRET_FILE=/run/secrets/sms-secret
   LIBERIAEMR_SMS_ALLOWED_HOSTS=api.orange.com
   ```

   The hosts are matched exactly and there is no default: with an empty list nothing is sent.
3. `dc up -d backend`. This restarts OpenMRS, so choose a quiet time.

Never put the secret in a setting, a template, an email or a ticket.

**To change the secret**, write the new one to the same file and run `dc restart backend`.

## 3. Settings

They are system settings, changed over REST by someone who may manage them. They take effect at once.

```bash
dc exec backend curl -s -u <user> -H 'Content-Type: application/json' -d '{"value":"orange"}' \
  http://localhost:8080/openmrs/ws/rest/v1/systemsetting/liberiaemr.sms.provider
```

| Setting | Default | Meaning |
| --- | --- | --- |
| `liberiaemr.sms.enabled` | `false` | Only `true` turns it on |
| `liberiaemr.sms.provider` | blank | Section 1 |
| `liberiaemr.sms.senderName` | blank | As registered |
| `liberiaemr.sms.baseUrl` | blank | Only for `infobip`, `http`, or a provider's sandbox. `https://` and the host, no path |
| `liberiaemr.sms.httpTemplate` | blank | Section 7 |
| `liberiaemr.sms.orange.countrySenderNumber` | `2310000` | Orange's number for the country |
| `liberiaemr.sms.defaultCountryCode`, `.nationalNumberLength`, `.trunkPrefix` | `231`, `9`, `0` | How a number written without a country code is read. `none` where there is no leading 0 |
| `liberiaemr.sms.allowedCountryCodes` | blank | Blank: the default country only. Otherwise a list, such as `231,232` |
| `liberiaemr.sms.timeoutSeconds` | `20` | 1 to 120 |
| `liberiaemr.sms.maxPerMinute`, `.maxPerDay` | `30`, `500` | Limits of this server. They bound the cost of a mistake: set the daily one to a little more than a busy day |
| `liberiaemr.sms.maxAttempts` | `3` | 1 to 5, only where it is certain that nothing was sent |

A number is accepted with or without the country code, with spaces, dashes or brackets. The gateway checks the
length, 9 digits for Liberia ([ITU](https://www.itu.int/dms_pub/itu-t/oth/02/02/T02020000790011PDFF.pdf)), and not the operator's
prefix, because new ones are opened from time to time. Two numbers in one field are refused.

If `liberiaemr.sms.provider.apiKey` still exists on a server and holds a value, an older version declared it and
nothing reads it. Move the value to the secret file, delete the setting, and ask the provider for a new key.

## 4. Look at the state

These addresses need the privilege **Manage SMS Gateway**. No role holds it until the MOH names one; the
super user has it. All are under `/openmrs/ws/rest/v1/liberiaemr/sms`.

| Request | Answer |
| --- | --- |
| `GET /status` | On or off, the provider, what is missing (`problems`), how many were sent in the last minute and day. `sendsNothing: true` when no message can leave |
| `GET /balance` | The provider's figures, for `orange` and `twilio`. It works while the gateway is off, so use it to check the account first |
| `GET /messages?limit=50` | The newest send records |
| `GET /reminders` | The reminder job: on or off, what is missing, and the counts of the last days (section 9) |
| `POST /test` | Section 5 |

## 5. Send a test message

1. `GET /status` shows no `problems`.
2. Set `liberiaemr.sms.enabled` to `true`.
3. Send to your own phone. Ask first if it is someone else's:

   ```bash
   dc exec backend curl -s -u <user> -H 'Content-Type: application/json' -d '{"to":"<number>"}' \
     http://localhost:8080/openmrs/ws/rest/v1/liberiaemr/sms/test
   ```

4. `"status": "ACCEPTED"` means that the provider took it. **Look at the phone** to know that it arrived, and that the
   sender name is right. Try a phone of each operator.
5. If nothing else uses the gateway yet, set `enabled` to `false` again.

The text is fixed. One test a minute and ten a day are allowed. Each is recorded with the user who sent it.

| Status | Meaning | Do |
| --- | --- | --- |
| `NOT_SENT` | The gateway did not try. `SWITCHED_OFF`, `NOT_CONFIGURED`, `INVALID_NUMBER`, `COUNTRY_NOT_ALLOWED`, `LIMIT_REACHED` | Follow the reason; `/status` names what is missing |
| `REFUSED` | The provider said no | `http-401` or `token-http-401`: the account. `http-400`: often the sender name. Otherwise look the code up at the provider |
| `GAVE_UP` | Nothing was sent. The provider was busy, or could not be reached (`ConnectException`, `UnknownHostException`, `SSLHandshakeException`) | Check the internet connection, then try again |
| `UNKNOWN` | It may have been sent: a time-out or a server error | Look at the phone and at the provider's portal. The gateway never repeats it |

## 6. Switch it off

To stop only the reminders, set `liberiaemr.reminders.enabled` to `false`. To stop every SMS, set
`liberiaemr.sms.enabled` to `false`. Nothing leaves from that moment, on this server. A request that is already on its
way, for up to the time-out, is not called back.

If that cannot be done, empty `LIBERIAEMR_SMS_ALLOWED_HOSTS` in the env file and run `dc up -d backend`. If the
secret may have leaked, also cancel it at the provider: that stops it everywhere.

Both must be done on each server that sends.

## 7. Another provider, without code

Set the provider to `http`, `liberiaemr.sms.baseUrl` to its address, and `liberiaemr.sms.httpTemplate` to a description of
its API. This example is for Termii, after its
[documentation](https://developers.termii.com/messaging-api). It was not tried with an account:

```json
{
  "method": "POST",
  "path": "/api/sms/send",
  "format": "json",
  "authentication": { "type": "none" },
  "body": {
    "api_key": "{{secret}}",
    "to": "{{toDigits}}",
    "from": "{{sender}}",
    "sms": "{{text}}",
    "type": "plain",
    "channel": "generic"
  },
  "response": {
    "successPath": "/code",
    "successValues": ["ok"],
    "idPath": "/message_id",
    "errorPath": "/code"
  }
}
```

| Part | Holds |
| --- | --- |
| `method` | `POST` (default) or `PUT` |
| `path` | After the address in `baseUrl`. It may use `{{sender}}` and `{{username}}` only |
| `format` | `json` (default) or `form`. A form body is flat |
| `headers` | More headers, if the provider needs them. Not for keys |
| `authentication` | `type`: `none`; `basic` (account and secret); `bearer` (secret); `header` with `header` and an optional `prefix`, for example `{"type":"header","header":"X-API-Key"}`; `oauth2` with `tokenUrl` and an optional `scope`. The host of `tokenUrl` must be allowed too |
| `body` | Any JSON. Placeholders: `{{to}}` (`+231…`), `{{toDigits}}` (`231…`), `{{text}}`, `{{sender}}`, `{{username}}`, `{{secret}}`, `{{reference}}` (our id of the message) |
| `response` | `successPath` with `successValues`: where the answer says that it was accepted. `idPath`: the provider's id. `errorPath`: a short code. These are [JSON pointers](https://www.rfc-editor.org/rfc/rfc6901): `/messages/0/id`. `tryLaterStatuses`: more 4xx statuses, besides 429, that mean "not sent, try later". `statusOnly: true` when a 2xx alone means accepted |

A mistake in the template is named by `GET /status`, and nothing is sent until it is right. Write
`{{secret}}`, never the key itself: settings can be read over REST and are in every backup.

Not possible with a template: a provider that takes the number and the text in the address (they would end up
in the logs of every server on the way), a signed request, or an answer that is not JSON, unless `statusOnly` is enough.
Such a provider needs an adapter: one class that implements `SmsProvider`, and one line in `SmsProviders`.

## 8. What is kept

`liberiaemr_sms_message` holds one row for each message: when, why, through whom, the last two digits of
the number, the outcome, and the provider's id. It holds no text, no full number and no patient. It stays on the
server that sent the message and is in its backups. Nothing deletes old rows yet; how long to keep them is open.

The provider keeps its own records of numbers and texts. See section 1.

## 9. Appointment reminders

Only on facility servers, and only after the Ministry has confirmed the rules. What is sent, to whom and when:
[appointments.md](../metadata-specs/appointments.md), section 5. Do the steps in this order, on one facility first.

**Step 1: without sending.**

1. Set `liberiaemr.sms.provider` to `log`, `liberiaemr.sms.enabled` to `true`, then `liberiaemr.reminders.enabled` to `true`.
2. `GET /reminders` must show no `problems`.
3. Look again after ten minutes, between 09:00 and 17:00. `sendsNothing` is `true`, and `days` shows how many
   clients are due tomorrow and how many messages would go out. Ask the facility whether that is plausible.
4. Set `liberiaemr.reminders.enabled` to `false`.

The `log` provider leaves records as if the messages had been sent, so **these clients get no reminder for that day**,
also after the provider is changed. Change it after 17:00, or tell the facility.

**Step 2: to your own phone.** The job stays off.

1. Set up the account and the provider (sections 2 and 3), and send the test message (section 5).

**Step 3: for real.**

1. Set `liberiaemr.sms.maxPerDay` a little above the number of step 1.
2. Set `liberiaemr.reminders.enabled` to `true` in the morning, before 09:00.
3. Check `GET /reminders` during the day, and the balance at the provider in the evening.

The log has one line a day, after the window: `Appointment reminders for 2027-01-11: 12 clients due, …`.

| In `days` | Meaning |
| --- | --- |
| `due` | Clients with a Scheduled appointment that day |
| `sent` | Accepted by the provider. Not proof that it arrived |
| `unknown` | It may have been sent. It is never sent again |
| `waiting` | Offered again while the window is open |
| `notSent` | By reason: appointments.md, sections 5.2 and 5.5. Most are rules, not faults: many clients will be `NOT_ASKED` at first |

In a small facility a reason can point to a person. Do not pass the counts on with the reasons.

**To stop at once**, see section 6. The next message no longer goes out, also in the middle of a list.

**After a restore** of the database, reminders must be off before the backend starts, and stay off until the next day:
[backup-restore.md](backup-restore.md), steps 3 and 7.

**Costs.** One message for each client and day with an appointment. The standard wording fits one SMS, and a longer one is
refused. `maxPerDay` is the most a server can spend in 24 hours; ask the provider for a limit on the account too.
Every facility server spends from its own account, or all from a shared one.
