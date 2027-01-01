# Metadata specification: care after gender-based violence

DAK process EMR.GBV (LE-351): one form, *Private Consultation* v1.0, for the first visit and every follow-up.
Implemented in `content-packages/content-liberia-national/`. The privilege and the role are in `content-common`, with
the other module privileges.

> Status: **first cut, not clinically approved.** Until the Ministry answers the questions in section 8, content and
> access follow WHO guidance. Items marked ⚠ need the clinical lead, the Ministry or the terminology owner.

Data elements EMR.GBV.NDE1 to NDE7 are traced in [`../dak/traceability-gbv.csv`](../dak/traceability-gbv.csv).

## 1. Sources

| Short name | Source | Used for |
| --- | --- | --- |
| WHO 2020 | WHO, UNFPA, UNHCR. *Clinical management of rape and intimate partner violence survivors: developing protocols for use in humanitarian settings*. 2020. [WHO page](https://www.who.int/publications/i/item/9789240001411), [text, as hosted by UNHCR](https://emergency.unhcr.org/sites/default/files/2024-01/CMR-IPV-protocols%20(humanitarian).pdf) | Time limits, consent, records, follow-up |
| WHO 2014 | WHO, UN Women, UNFPA. *Health care for women subjected to intimate partner violence or sexual violence: a clinical handbook*. WHO/RHR/14.26, 2014. [Text](https://platform.who.int/docs/default-source/mca-documents/policy-documents/operational-guidance/NAM-GBV-19-01-OPERATIONAL-GUIDANCE-2018-eng-Clinical-handbook-for-intimate-partner-violence.pdf) | Types, relationship, body areas, records |
| WHO 2024 | WHO. *Guidelines for HIV post-exposure prophylaxis*. 2024. [Overview](https://www.who.int/publications/i/item/9789240095137) | Check of the PEP time limit. Only the overview page was read |

- WHO's *Responding to children and adolescents who have been sexually abused* (2017) could not be opened. Only WHO's
  [summary](https://www.who.int/news/item/19-10-2017-responding-to-children-and-adolescents-who-have-been-sexually-abused)
  was read. Nothing in the form rests on it.
- WHO [plans](https://www.who.int/publications/who-guidelines) a second edition of its guidelines on violence against women
  for the first quarter of 2027. Check this form against it.

What they say, and what the form does:

| Topic | WHO | In the form |
| --- | --- | --- |
| HIV PEP | As soon as possible, no later than 72 hours after the event (WHO 2020, p. 24; WHO 2014, pp. 55 and 56; WHO 2024 adds: ideally within 24 hours) | Shown as information |
| Emergency contraception | As soon as possible, within 5 days or 120 hours (WHO 2020, pp. 23 and 61, Step 5 *Prevent pregnancy* and Annex 7; WHO 2014, p. 51) | Shown as information |
| Consent | For each part of the examination, for evidence and for sharing. Any part can be refused (WHO 2020, pp. 15 and 45; WHO 2014, p. 44) | One question for each step. No refusal stops the form |
| Records | Kept confidential and locked, seen only by those who need to know, with coding where possible (WHO 2020, pp. 9, 13 and 32; WHO 2014, pp. 12 and 28). The place of care does not show others why the client came (WHO 2020, p. 10) | A neutral name and an additional role: section 5 |
| Findings | Described clearly, without a conclusion about rape (WHO 2020, p. 21) | Text for each body area |
| Follow-up | 2 weeks, 1 month, 3 months and 6 months (WHO 2020, pp. 28 and 29; WHO 2014, p. 59) | Shown as information. The date is agreed with the client |
| Referral | Only what the client wishes (WHO 2020, p. 13) | Asked only after consent to referral |

Where WHO and the DAK document differ, the form follows WHO:

| Topic | DAK document | WHO, used here |
| --- | --- | --- |
| Follow-up (proposed there) | 2 weeks, 6 weeks, 3 months | 2 weeks, 1 month, 3 months, 6 months |
| Consent | Five steps | Also asks separately about a genital examination |
| Types of violence | Sexual, physical, emotional, economic | Also controlling behaviour. Economic stays, from the DAK document |
| PEP (proposed there) | After testing where possible | Testing is offered, with consent, and a refusal does not rule out PEP (WHO 2020, p. 24; WHO 2014, p. 64) |
| Injuries | Body map and text | WHO also has drawings. This version has text only |

WHO 2020 says *no later than* 72 hours on page 24 and *preferably within* 72 hours in Annex 9 (p. 66). The form shows the first.

## 2. Private Consultation

One form for one visit. Encounter type *Private Consultation*. Variables are under `concept.gbv.*` unless written as CIEL.

| Question | Saved as | Shown |
| --- | --- | --- |
| Date and time of the visit | encounter date and time | Always. **The only required question** |
| First or follow-up visit | `visit-kind` | Always |
| Consent: examination, genital examination, evidence, photographs, sharing, referral | `consent-*`; CIEL 1065, 1066 | Always; genital after consent to an examination |
| What may be shared, with which service | `sharing-details`, text | After consent to sharing |
| Type of violence, several | `violence-type` | Always |
| Date and time of the event; exact, estimate, not known | `event-datetime`, `event-time-known` | Always |
| Relationship, several | `relationship` | Always. **A name is never asked** |
| Injuries in six body areas | `injuries-*`, text | After consent to an examination, and to a genital one for that area |
| HIV test, PEP, pregnancy test, emergency contraception, STI treatment, tetanus and hepatitis B vaccine, counselling | `care-*`: not offered, offered and declined, accepted and not yet given, accepted and given, not needed | Always. Pregnancy test and emergency contraception not for a male client |
| Final HIV test result | `hiv.test-result`, as on the HIV Testing form | HIV test done, or a result is saved |
| Notes on care | `care-notes`, text | Always |
| Safety plan: made, declined | `safety-plan` | Always |
| Referral: other health care, psychosocial support, legal services, police, safe shelter | `referral-*`: agreed, declined, not offered | After consent to referral |
| Safe ways of contact, and details | `safe-contact`, `safe-contact-details` | Always; no details for *Do not contact* |
| Follow-up date | `follow-up-date` | Always |

- **Every step can be declined and the form still saves.** A blank answer means that the question was not asked.
- The HIV result stays until it is cleared, also when the answer about the test is corrected.
- If consent is changed to *No* later, the answers under that step are voided.
- **The time limits are information.** They are shown for sexual violence and while the type is blank. The form does not check
  the time, choose care or give a dose. All care can be recorded at any time after the event.
- **It sends nothing.** No order, appointment, message, referral or report follows from it. It prints no medical report.
- **It stores no photographs and no samples**, only the consent. Photographs are not added to the chart as attachments.
- The time of the event is stored to the minute. Keep the clock of each workstation on Liberia's time.

## 3. What a report needs

The indicators RMNCAH-022 and RMNCAH-029 are **not built**. The form holds what they need:

| Part | Where |
| --- | --- |
| Cases | *Private Consultation* encounters with `visit-kind` *First visit*, and a type of violence |
| Type of violence | `violence-type` |
| Time since the event | encounter date and time minus `event-datetime`; `event-time-known` says whether it is an estimate |
| HIV test offered, done and its result | `care-hiv-test`, `hiv.test-result` |
| PEP given, emergency contraception given | `care-pep`, `care-ec`: *accepted and given* |

A report shows totals only. Small numbers can point to one person, so a rule for them is needed first (question 11).

## 4. Concepts

⚠ **Terminology owner.** CIEL 1065, 1066, 1067, 5622, 703, 664 and 1138 are already in use. Everything in
`concepts/gbv-national.csv` is local and unmapped. The OCL exports that `content-common` ships have *Sexual abuse* (CIEL 152370) and
*Victim of sexual aggression* (CIEL 123160), which are diagnoses, and no fitting term for the other questions. The full
CIEL release was not available to check.

## 5. Access

Closed by default. WHO asks that only those who need to know see these records.

| Who | Private Consultation |
| --- | --- |
| A provider with a clinical role **and** the additional role *Private Consultation Provider* | Read and write |
| Every job role alone: Nurse, Midwife, Clinician, Physician Assistant, Facility in-charge, Systems Administrator, Pharmacist, Lab Technician, Registrar, Records Officer, Finance, and the national roles | None |

- **How to give access.** An administrator adds *Private Consultation Provider* to the account of a named provider who has been
  trained, and keeps the clinical role. Nurse, Midwife, Clinician and Physician Assistant were tested. Never use a shared account.
- The role holds one privilege, *Manage Private Consultation*. No other role holds it. Details:
  [module-access-enforcement.md](../security/module-access-enforcement.md#private-consultations).
- **Only a super user can add the role today.** OpenMRS lets a user give a role only when they hold all its privileges. Another
  administrator who tries sees *You must have privilege 'Manage Private Consultation' in order to assign it*, and nothing is saved.
  They see the same when they save another change to the account of a provider who has the role, so a super user does that too.
- Merging two records of one client moves these encounters as well, whoever merges. That user still does not see them.
- A visit in which something was recorded cannot be deleted, whatever it is and whoever asks. Only a super user can.

What other staff see:

| Place | What it shows |
| --- | --- |
| Encounter, form and forms menu | A neutral name. Neither is listed for a user without the role |
| Visit | The ordinary visit, without this encounter. No visit type was added |
| Queue, appointment, reminder | No queue or service was added. Use the ordinary outpatient ones and write no reason. The reminder names the facility, date and time only |
| Alerts, flags, programmes | None was added |
| Timeline, discharge summary, print-outs | Only what the reader may open |
| External records at another facility | Nothing: section 6 |
| Sync conflicts page | Which fields differ, without their values |
| Audit log | That a record was created, changed or deleted, by its number, as for every record |

Staff can protect the client as well: write the reason for the visit as *private consultation* in every other place. A medicine in the
order basket, a laboratory test, a referral or a visit note follows the access of the pharmacy, the laboratory and general consultation.

## 6. Sync

- **Central receives the record** with the rest of the facility's data. The same role is needed to open it there.
- **Other facilities do not.** Central leaves the encounter and everything recorded in it out of an import. This is fixed in the module
  ([ADR 0007](../adr/0007-pulled-record-scope.md)).

## 7. Not covered

Body drawing, the client's own account in their words, place of the event, samples and chain of custody, a mental health
assessment, a medical report, emergency access with a reason, a list of who viewed a record, and the two indicators.

## 8. ⚠ Open items

Until they are answered, the form uses the default in the last column.

For the Ministry:

| | Question | Default, and its source |
| --- | --- | --- |
| 1 | Is *Private Consultation* the right neutral name? It stays neutral only if other services use it too | Used here only |
| 2 | Which providers may hold the additional role, who approves it, and who reviews the list? | Nobody until an administrator gives it. Need to know (WHO 2020, p. 32) |
| 3 | May another clinician open a record in an emergency, with a reason and a notice to the facility lead, as the DAK document proposes? | No |
| 4 | Should central hold these records, and may another facility see that there is one? | Central yes, other facilities no. Need to know (WHO 2020, p. 32) |
| 5 | From what age may a client consent alone? Who consents for a child? | The form has no rule. WHO: a parent or guardian usually consents, and the child is asked too (WHO 2020, pp. 15 and 37) |
| 6 | Does Liberian law require a report, for children or adults? To whom, and who sends it? | Nothing is sent. WHO: know the law, tell the client its limits first, and weigh each child's case (WHO 2020, pp. 16 and 36) |
| 7 | What must a medical report for the police contain, who signs it, and who keeps a copy? | No report is printed. WHO: the client alone decides who gets it (WHO 2020, p. 21) |
| 8 | Which services may a client be referred to, and how is the referral sent? | Five kinds, with consent, and nothing sent (WHO 2020, p. 13) |
| 9 | How long is the record kept, and may a client ask to see or remove it? | As every record |
| 10 | Must every view of a record be listed and reviewed, as the DAK document says? | Not built |
| 11 | What exactly do RMNCAH-022 and RMNCAH-029 count, and how are small numbers shown? | Not built |

For the clinical lead:

12. Do the national guidelines give the same time limits for PEP and emergency contraception? Should the follow-up be WHO's or the
    DAK document's?
13. Are the types of violence, the relationships and the body areas right?
14. Should the client's own words, the place of the event or a body drawing be recorded? They add detail that can identify people.
15. Should an HIV test, a vaccine or a medicine given here also go into its usual form? Nothing is copied now, so that no other form
    points to this visit. The usual register then lacks it.
16. Should the form list the signs that need emergency care first?
17. Is a mental health assessment wanted, with which tool?
