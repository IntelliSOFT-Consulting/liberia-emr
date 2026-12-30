# Metadata specification: SRH Visit

First part of DAK process EMR.SRH (LE-666): one form, *SRH Visit* v1.0, for sexual and reproductive health,
with the focus on sexually transmitted infections (STI). Implemented in
`content-packages/content-liberia-opd-ipd/`, because clients are seen in outpatient care and the form reuses
a concept of that package.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

Sources: data elements EMR.SRH.NDE1 to NDE3 and the process notes of the DAK document, traced in
[`../dak/traceability-srh.csv`](../dak/traceability-srh.csv). Where the DAK document gives no answer list,
the list follows the data dictionary of the WHO HIV digital adaptation kit
([smart-hiv](https://github.com/WorldHealthOrganization/smart-hiv), HIV.B.DE226 to DE234), which has WHO's
five STI syndromes. *Scrotal swelling* and *inguinal bubo* are not in it. They are further names from WHO
syndromic management; no copy of that guideline was available to check them.

## 1. Name

The form and its encounter type are called **SRH Visit**. The name is shown in visit lists, where someone
standing near the screen can read it. It does not say why the client came: the DAK process also covers
infertility, menstrual health and adolescent care. The full words are on the forms menu, which is the same
for every client.

## 2. Form

**Only the visit date is required.** The client may skip any question. A blank answer means *not
recorded*, never *No*. Variables are under `concept.srh.*` unless written as CIEL or *reused*.

| Section | Questions | Saved as |
| --- | --- | --- |
| Visit | Visit date | encounter date |
| | Pregnant: yes, no, not known. Not asked for a male client | `pregnant` |
| Symptoms | Discharge from the urethra, vaginal discharge, pain on passing urine, genital ulcer or sore, genital itching, lower abdominal pain, swelling of the scrotum, swelling in the groin, other (with text), no symptoms, not disclosed | `symptoms`, `other-symptom`; CIEL 123529, 123396, 118771, 157544, 125203, 125207 |
| | Days | reused `duration-of-symptoms` |
| Syndrome | Urethral discharge syndrome, vaginal discharge syndrome, genital ulcer disease syndrome, lower abdominal pain, scrotal swelling, inguinal bubo, partner of a client with an STI, other (with text), none | `syndrome`, `other-syndrome` |
| Tests | Syphilis, HIV, other, offered but not wanted, none | `tests`; CIEL 165303, 1040, 5622, 167156, 1107 |
| Treatment | Given: yes, no; what was given | `treatment-given`, `treatment-details` |
| | Number of condoms given | `condoms-given` |
| Partner notification | Offered: yes, no | `partner-offered` |
| | Accepted, not wanted, not decided yet | `partner-response` |
| | How: the client tells the partner, a health worker tells the partner, other | `partner-method` |
| | Told: yes, not yet, not known | `partner-done` |
| Counselling, follow-up and referral | Adolescent counselling: yes, no; topics | `adolescent-counselling`, `adolescent-topics` |
| | Follow-up date | `follow-up-date` |

- **The provider chooses the syndrome.** Nothing is suggested, calculated or checked against the symptoms.
  A client can have more than one.
- **A syndrome is not a diagnosis entry.** It is not added to the list of diagnoses, and no report reads it.
- **Emergency.** For lower abdominal pain the form says that it does not check for an emergency and points
  to the *Emergency Assessment* form. It lists no signs, because no source at hand gives them (question 8).
- **Tests.** Only which tests were done or ordered is recorded. Results stay with the laboratory, and an
  HIV test is recorded on *HIV Testing* ([hiv.md](hiv.md)).
- **Treatment** is a record in the provider's own words. The form names no medicine and no dose. It does not
  order, dispense or charge.
- **Partner.** The form says not to write the partner's name. *Told* can also be recorded at a later visit,
  when nothing is offered again.
- **Pregnancy.** Only when the answer is *Yes* does the form point to antenatal care. The answer has its own
  concept, because vaccination rules read CIEL 5272 as the trimester.
- **Follow-up date.** It is a local date and **books nothing**. CIEL 5096 would book an Outpatient
  Department appointment ([appointments.md](appointments.md)).
- **Referral.** The form points to the [Referral](referral.md) form and asks nothing about it here.
- **Adolescents.** The question is for clients aged 10 to 19, as in the WHO data dictionary (HIV.B.DE56). It is always shown, so a
  wrong date of birth hides nothing. No rule for minors is built (question 3).

## 3. Not asked, on purpose

- **Sexual behaviour**: number or sex of partners, condom use, sex work. See question 6.
- **Neonatal conjunctivitis.** The client would be a newborn, which does not fit a form with partner
  notification.
- **Anorectal discharge.** It is on WHO's list. It can be written under *Other* (question 7).

## 4. Concepts

⚠ **Terminology owner.** CIEL 118771, 125203, 157544, 167156, 123396, 123529, 125207, 165303, 1040, 1065,
1066, 1067, 1107 and 5622 were read from the OCL exports that `content-common` ships. Those exports have no
fitting term for the concepts in `srh-opd-ipd.csv`, so they are local and unmapped. The full CIEL release was
not available to check; it may have terms for the syndromes and for partner notification. To confirm:

- CIEL 123529 is named *Urethrorrhoea*, with the synonym *Urethral discharge*. CIEL 125207 is *Swelling of
  inguinal region*. CIEL 167156 is *Refused*, with the synonym *Declined*, and is shown as *Not wanted*.
- CIEL 165303 and 1040 are laboratory tests. Here they are only answers that name the test.

## 5. Access

⚠ The approved module matrix has no row for sexual and reproductive health. The form and its encounter type
belong to **General Consultation**, and the encounter type names *Manage General Consultation* as the
privilege to view and to edit, as the HIV types do. No role or privilege changed.

| Role | SRH Visit |
| --- | --- |
| Nurse, Physician Assistant, Facility in-charge, Systems Administrator | Read and write |
| Midwife, Lab Technician, Pharmacist, Registrar, Finance | None |
| Clinician, Records Officer | Outside the matrix, and not given this form |

**The DAK document names the midwife as a user of this process, and midwives cannot open the form today**
(question 1). Merge two records of one client with an account that holds *Manage General Consultation*.
With another account the SRH encounters are not moved.

## 6. ⚠ Open items

For the MOH:

1. Who may read and who may write these records? Should midwives? Should sexual and reproductive health have
   its own row in the matrix?
2. Please share the national STI guideline. Do its syndrome names differ from the ones used here?
3. **Confidentiality for adolescents.** From what age may a client consent alone? Who may see the record, and
   may a parent or guardian? Until this is agreed (Q13), the form shows no rule.
4. Is *SRH Visit* the right name in visit lists?
5. Should STI syndromes be reported? If so, which indicators, and from which record?

For the clinical team:

6. Is any question about sexual behaviour needed? If so, which, why, and who may read the answer?
7. Is the symptom and syndrome list right? Is *anorectal discharge* needed as a choice of its own?
8. Which signs in lower abdominal pain or scrotal swelling need emergency care, from which guideline? They
   can then be listed on the form.
9. Must a syndrome, or the offer of HIV and syphilis tests, be required?
10. Should treatment be a list from the national guideline instead of text?
11. Are the ways to tell a partner right? Is a contact slip used? How is the partner's own visit linked, if
    at all?
12. Which topics belong to adolescent counselling? The DAK document says *Topics* and gives no list.
13. Should an examination be recorded? The process names it; the data elements do not.
14. Is a follow-up date that books nothing enough, or is a booking under a neutral service name wanted?

## 7. Not covered

Infertility, menstrual health, examination findings, STI history, partner treatment, messages to clients,
and STI indicators. Contraception is on the Family Planning form, and gender-based violence is a process of
its own.
