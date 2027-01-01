# 0017: SMS gateway: our own small one, with the provider chosen by a setting

**Status:** Accepted by the product owner (1 January 2027). The rules on the client's consent are interim until the
Ministry of Health confirms them ([appointments.md](../metadata-specs/appointments.md), section 5.1).
**Ticket:** LE-16

## Context

Appointment reminders (EMR.K) need a way to send an SMS. The product owner asked for two things: reuse
what the community has, and choose any of the popular African providers by configuration or by an adapter.

This decision is about sending only. Who may be sent a message, what it says and when it goes are decided
in [appointments.md](../metadata-specs/appointments.md), section 5.

## Options

What is written here about the two community modules was read in their code in December 2026.

| | Connect for Life `openmrs-module-sms` | Bahmni `communication` module and `sms-service` | Our own, in `liberiaemr` |
| --- | --- | --- | --- |
| Providers | Any with an HTTP API, by a JSON template. Eight templates included, none of them for Orange, Africa's Talking or Infobip | One at a time, by code: a `SMSSender` interface with one implementation | Four adapters, and any other by a JSON template |
| Upkeep | Last commit May 2024 | Active | Ours |
| Fits our platform | Built for platform 2.0.1, `commons-httpclient` 3, needs the reporting module | Module yes (2.8). The service is one more container at every site | Yes; no new library |
| Consent | None | None | The caller must supply the decision, or nothing is sent |
| Sending twice | Repeats failed sends | No repeat, no record of what was sent | One message for each key; an unclear outcome is never repeated |
| Privacy | Stores number and text; has pages for bulk and free text | Number and text pass through a second service | Stores neither |
| O3 pages | `openmrs-esm-patient-communications` | None | None needed now |

**Connect for Life** is the closest to the request, because its template needs no code. But we would have to
move it to a new platform and HTTP library, add consent, and take out bulk sending and the stored texts. That
is a fork of a module nobody else is updating.

**Bahmni** is maintained, but it does not give the choice of provider: a second provider means a change to
their service, and each facility server would run another Java container.

## Decision

1. **Build a small gateway in the `liberiaemr` module**, in the style of the MFL sync (ADR 0009). Reuse two
   ideas: the template from Connect for Life, and the small sender interface from Bahmni. No code is copied.
2. **One setting chooses the provider**, `liberiaemr.sms.provider`: `orange`, `africastalking`, `twilio`,
   `infobip`, `http` (any other, described by a template) or `log` (sends nothing, for tests).
3. **Off by default, and off means off.** `liberiaemr.sms.enabled` is read at every send. It also stops the
   test message.
4. **The account and the allowed hosts come from the deployment environment only.** A setting can be read and
   changed over REST; these cannot. There is no default host.
5. **The caller supplies a purpose, a key, the finished text and its consent decision.** No decision means no.
   The gateway does not know the consent rules.
6. **Never twice.** The record is saved before the request goes out, with a unique key. After a time-out, a
   server error or an answer that cannot be read, the outcome is *unknown* and the message is not sent again.
   Only when it is certain that nothing went out may it be offered again: three times at most, after 5 and then
   10 minutes, or later if the provider says so.
7. **The gateway does not repeat by itself.** It keeps no text, so the job offers the message again with the
   same key. This way consent is checked again before each attempt.
8. **The record holds no number and no text**: time, purpose, provider, masked number (last two digits),
   status, reason, the provider's id and the attempts. The log holds less.
9. **The record is not synced.** It says what this server sent. In central's database it would look like
   central's own, and it would count against its limits. `validate-content.sh` keeps it out.
10. **Limits**: a number per minute and per day for each server, and only the default country unless others are
    listed. They bound the cost of a mistake.
11. **Bahmni's `sms.*` switches stay off.** They need Bahmni's module and check no consent.

The two unused settings `liberiaemr.sms.provider.url` and `liberiaemr.sms.provider.apiKey`, once meant for
sign-in codes, are removed: a key does not belong in a setting. A later sign-in code uses this gateway with a
purpose of its own.

## Which server sends: the facility, for now

Decided by the product owner on 1 January 2027, interim until the Ministry confirms. The reminder job runs on facility
servers only, and is off until a facility turns it on.

The gateway works the same at a facility and at central. Only one of them
may send: each server knows only its own keys, so if both did, a client would get two messages.

| | Facility sends | Central sends |
| --- | --- | --- |
| Appointments | It has them | **It does not have them today**: the appointment tables are not among the entities that sync ([coverage](../architecture/sync-entity-coverage.md)). Only the return date recorded on a form arrives, as an observation |
| Consent, phone number, cancellations | Current | As old as the last sync. A withdrawal or a cancellation can arrive after the message |
| Internet | Often absent. A message then waits, and may be too late | Reliable |
| Provider account | One on each server, or one shared by all: more places to keep a secret and to pay | One |
| A client seen at two facilities | Each reminds of its own appointment | One place could combine them |

A third way is that the facility decides and central passes the message on. It needs a new, secured path
between them and is not built.

**Why the facility:** the appointments and the current consent are there. A message that cannot go out in time
is dropped.

## Consequences

- Another provider with a plain HTTP API is a setting and a host name, not a release. The limits of the template
  are in the [runbook](../runbooks/sms-gateway.md): POST or PUT, an answer in JSON.
- A provider that changes its API is ours to follow.
- "Accepted" means that the provider took the message. Delivery reports are not read: they need an address
  that the provider can reach from outside, which a facility does not have.
- Some messages are lost rather than sent twice. For a reminder this is the better mistake. A sign-in code
  would need a new key for each code, which it has anyway.
- No provider has been tried with a real account. The runbook lists what was checked against their documentation
  and what was not.
