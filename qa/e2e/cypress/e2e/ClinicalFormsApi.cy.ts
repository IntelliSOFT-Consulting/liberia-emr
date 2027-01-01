import {
  answer, type Context, day, flatten, formSchema, type FormSchema, now, obs, type ObsPayload,
  patientWithVisit, type Question, question, questionsOf, saveAs, savedObs, valueOf, voidPatient,
} from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * The clinical forms added in December 2026, checked against the running server rather than the
 * browser: each loads in one published version; every concept and coded answer it records exists;
 * a role that may use it stores an answer to every question and reads the same values back; a role
 * that may not is refused. A technical pass is not clinical approval of a form's content.
 */

type FormCase = { ticket: string; name: string; version: string; patient: 'woman' | 'baby'; writes: Array<string>; refused?: string };

const FORMS: Array<FormCase> = [
  { ticket: 'LE-341, LE-709', name: '3. Third Stage of Labor and Delivery', version: '1.4', patient: 'woman', writes: ['Midwife'], refused: 'Pharmacist' },
  { ticket: 'LE-342, LE-651, LE-700', name: 'Newborn PNC', version: '1.2', patient: 'baby', writes: ['Midwife', 'Nurse'], refused: 'Pharmacist' },
  { ticket: 'LE-348, LE-349', name: 'OPD Consultation Form', version: '2.4', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-349', name: 'Triage Form', version: '2.3', patient: 'woman', writes: ['Nurse'] },
  { ticket: 'LE-342, LE-350, LE-681, LE-685', name: 'Immunization', version: '1.19', patient: 'baby', writes: ['Nurse'], refused: 'Pharmacist' },
  { ticket: 'LE-350', name: 'Nutrition Admission', version: '1.0', patient: 'baby', writes: ['Nurse'], refused: 'Midwife' },
  { ticket: 'LE-350', name: 'Nutrition Follow-up and Discharge', version: '1.0', patient: 'baby', writes: ['Nurse'], refused: 'Midwife' },
  { ticket: 'LE-352', name: 'Cervical and Breast Cancer Screening', version: '1.0', patient: 'woman', writes: ['Nurse', 'Midwife'], refused: 'Physician Assistant' },
  { ticket: 'LE-29', name: 'Inpatient Admission Form', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-29', name: 'Ward Round Note', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-29, LE-668', name: 'Discharge Summary', version: '1.1', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-646', name: 'NCD Visit', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-647', name: 'Emergency Assessment', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-648', name: 'Referral', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-649', name: 'Kangaroo Mother Care Enrolment', version: '1.0', patient: 'baby', writes: ['Nurse', 'Midwife'], refused: 'Physician Assistant' },
  { ticket: 'LE-649', name: 'Kangaroo Mother Care Daily Record', version: '1.0', patient: 'baby', writes: ['Nurse', 'Midwife'], refused: 'Physician Assistant' },
  { ticket: 'LE-709', name: 'Birth Record', version: '1.0', patient: 'woman', writes: ['Midwife', 'Nurse'], refused: 'Physician Assistant' },
  { ticket: 'LE-709', name: 'Death Notification', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant'], refused: 'Midwife' },
  { ticket: 'LE-649', name: 'Kangaroo Mother Care End of Care', version: '1.0', patient: 'baby', writes: ['Nurse', 'Midwife'], refused: 'Physician Assistant' },
  { ticket: 'LE-346, LE-662, LE-664', name: 'ANC Initial Visit', version: '1.6', patient: 'woman', writes: ['Midwife', 'Nurse', 'Physician Assistant', 'Facility in-charge'], refused: 'Pharmacist' },
  { ticket: 'LE-346, LE-662, LE-664', name: 'ANC Follow-up Visit', version: '1.5', patient: 'woman', writes: ['Midwife', 'Nurse', 'Physician Assistant', 'Facility in-charge'], refused: 'Pharmacist' },
  { ticket: 'LE-657', name: 'HIV Testing', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant', 'Facility in-charge'], refused: 'Midwife' },
  { ticket: 'LE-657', name: 'HIV Care Visit', version: '1.0', patient: 'woman', writes: ['Nurse', 'Physician Assistant', 'Facility in-charge'], refused: 'Midwife' },
];

type ConceptRow = {
  uuid: string;
  display: string;
  datatype: { display: string };
  answers: Array<{ uuid: string }>;
  hiAbsolute?: number | null;
  lowAbsolute?: number | null;
};

const run = `${Date.now()}`;
const password = runPassword('Forms');
const userFor = (role: string): Auth => ({ username: `e2e-forms-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

const concepts: Record<string, ConceptRow> = {};
const loadConcept = (uuid: string) =>
  cy.then(() => {
    if (concepts[uuid]) return;
    asAdmin('GET', `${REST}/concept/${uuid}?v=full`).then(({ body }) => {
      concepts[uuid] = body;
    });
  });

const recorded = (schema: FormSchema) =>
  flatten(questionsOf(schema)).filter((item) => ['obs', 'obsGroup'].includes(item.type) && item.questionOptions.concept);

const numberFor = (item: Question, concept: ConceptRow) => {
  const low = Math.max(Number(item.questionOptions.min || 0), Number(concept.lowAbsolute ?? 0));
  const limits = [item.questionOptions.max, concept.hiAbsolute].filter((limit) => limit !== undefined && limit !== null && limit !== '');
  const high = limits.length ? Math.min(...limits.map(Number)) : low + 2;
  return Math.floor((low + high) / 2);
};

const valueFor = (item: Question): unknown => {
  const concept = concepts[item.questionOptions.concept!];
  switch (concept.datatype.display) {
    case 'Numeric': return numberFor(item, concept);
    case 'Coded': return (item.questionOptions.answers?.length ? item.questionOptions.answers[0].concept : concept.answers[0].uuid);
    case 'Boolean': return true;
    case 'Date': return day();
    case 'Datetime': return now(-60);
    case 'Time': return '08:30:00';
    default: return `QA ${item.id}`;
  }
};

/** An answer to every question the form records, groups included, whatever its display condition. */
const everyAnswer = (schema: FormSchema): Array<ObsPayload> =>
  questionsOf(schema).filter((item) => item.questionOptions?.concept).map((item) => {
    if (item.type !== 'obsGroup') return obs(schema, item.id, valueFor(item));
    const { value: _none, ...group } = obs(schema, item.id, undefined);
    return {
      ...group,
      groupMembers: (item.questions ?? [])
        .filter((child) => child.type === 'obs' && child.questionOptions.concept)
        .map((child) => obs(schema, child.id, valueFor(child))),
    };
  });

describe('Clinical forms on the server', () => {
  const patients: Partial<Record<'woman' | 'baby', Context>> = {};
  const schemas: Record<string, FormSchema> = {};

  before(() => {
    [...new Set(FORMS.flatMap(({ writes, refused }) => [...writes, ...(refused ? [refused] : [])]))].forEach((role) =>
      createUser(userFor(role), [role]),
    );
    patientWithVisit('F', '1990-04-12').then((context) => { patients.woman = context; });
    patientWithVisit('M', day(-6)).then((context) => { patients.baby = context; });
    FORMS.forEach(({ name }) => formSchema(name).then((schema) => { schemas[name] = schema; }));
  });

  after(() => {
    voidPatient(patients.woman?.patient);
    voidPatient(patients.baby?.patient);
  });

  FORMS.forEach(({ ticket, name, version, patient, writes, refused }) => {
    describe(`${name} (${ticket})`, () => {
      it(`is live as version ${version}, and every concept and coded answer it records exists`, () => {
        const schema = schemas[name];
        expect(schema.version, 'live version').to.eq(version);
        const items = recorded(schema);
        expect(items.length, 'recorded questions').to.be.greaterThan(0);
        items.forEach((item) => {
          loadConcept(item.questionOptions.concept!);
          (item.questionOptions.answers ?? []).forEach(({ concept }) => loadConcept(concept));
        });
        cy.then(() => {
          const wrong = items.flatMap((item) => {
            const concept = concepts[item.questionOptions.concept!];
            if (concept.datatype.display !== 'Coded') return [];
            const allowed = concept.answers.map(({ uuid }) => uuid);
            return (item.questionOptions.answers ?? [])
              .filter((choice) => !allowed.includes(choice.concept))
              .map((choice) => `${item.id}: "${choice.label}" is not an answer of ${concept.display}`);
          });
          expect(wrong, 'answers the concept does not list').to.deep.eq([]);
        });
      });

      writes.forEach((role) => {
        it(`stores an answer to every question for the ${role}`, () => {
          const schema = schemas[name];
          recorded(schema).forEach((item) => loadConcept(item.questionOptions.concept!));
          cy.then(() => {
            const sent = everyAnswer(schema);
            saveAs(userFor(role), schema, patients[patient]!, sent).then(({ status, body }) => {
              expect(status, JSON.stringify(body?.error?.message ?? '')).to.eq(201);
              savedObs(body.uuid).then((stored) => {
                sent.flatMap((row) => (row.groupMembers ? row.groupMembers : [row])).forEach((row) => {
                  const match = stored.find(({ formFieldPath }) => formFieldPath === row.formFieldPath);
                  expect(match, `${row.formFieldPath} stored`).to.exist;
                  expect(match!.concept.uuid, `${row.formFieldPath} concept`).to.eq(row.concept);
                  const value = valueOf(match);
                  if (typeof row.value === 'number') expect(Number(value), row.formFieldPath).to.eq(row.value);
                  else if (!/^\d{4}-|^\d\d:/.test(String(row.value))) expect(value, row.formFieldPath).to.eq(row.value);
                });
              });
            });
          });
        });
      });

      if (refused) {
        it(`refuses the ${refused}`, () => {
          const schema = schemas[name];
          recorded(schema).forEach((item) => loadConcept(item.questionOptions.concept!));
          const stored = () =>
            asAdmin('GET', `${REST}/encounter?patient=${patients[patient]!.patient}&v=custom:(uuid)&limit=100`).its('body.results.length');
          cy.then(stored).then((before) => {
            saveAs(userFor(refused), schema, patients[patient]!, everyAnswer(schema)).then(({ status, body }) => {
              expect(status, 'refused').to.be.at.least(400);
              expect(JSON.stringify(body.error), 'refused for lack of access, not for bad data').to.match(/Module access denied|Privileges? required/);
            });
            stored().should('eq', before);
          });
        });
      }
    });
  });

  it('offers each danger sign once on Newborn PNC, with low body temperature and one bleeding answer (LE-651)', () => {
    // The form lists no answers of its own: it offers the answers of the concept.
    const signs = question(schemas['Newborn PNC'], 'newbornPostnatalComplications').questionOptions.concept;
    asAdmin('GET', `${REST}/concept/${signs}?v=custom:(answers:(uuid,display))`).then(({ body }) => {
      const labels = (body.answers as Array<{ display: string }>).map(({ display }) => display);
      expect(new Set(labels.map((label) => label.toLowerCase())).size, labels.join(' | ')).to.eq(labels.length);
      expect(labels.filter((label) => /low body temperature/i.test(label)), 'low body temperature').to.have.length(1);
      expect(labels.filter((label) => /stump|umbilic|cord/i.test(label) && /bleed/i.test(label)), 'bleeding from the stump').to.have.length(1);
    });
  });

  it('offers Newborn PNC on a male newborn and no female-only form (LE-342)', () => {
    api(userFor('Midwife'), 'GET', `${REST}/liberiaemr/forms?patientUuid=${patients.baby!.patient}`).then(({ body }) => {
      const names = (body.results as Array<{ name: string }>).map((form) => form.name);
      expect(names).to.include('Newborn PNC');
      ['3. Third Stage of Labor and Delivery', 'Cervical and Breast Cancer Screening'].forEach((name) => expect(names).not.to.include(name));
    });
  });

  it('has one pair of antenatal forms, which record a shared question under one concept (LE-346)', () => {
    const [initial, followUp] = [schemas['ANC Initial Visit'], schemas['ANC Follow-up Visit']];
    ['gestationalAge', 'fundalHeight', 'fetalHeartTone', 'systolicBloodPressure', 'diastolicBloodPressure', 'iptDoseAdministered', 'returnDate', 'tt1', 'tt2', 'tt3', 'tt4', 'tt5']
      .forEach((id) => expect(question(followUp, id).questionOptions.concept, id).to.eq(question(initial, id).questionOptions.concept));
    asAdmin('GET', `${REST}/form?q=ANC&v=custom:(uuid,name,published,retired)&limit=100`).then(({ body }) => {
      const live = (body.results as Array<{ name: string; published: boolean; retired: boolean }>)
        .filter((form) => form.published && !form.retired && /\bANC\b/.test(form.name)).map((form) => form.name);
      expect(live.sort(), 'antenatal forms in use').to.deep.eq(['ANC Follow-up Visit', 'ANC Initial Visit']);
    });
  });

  it('records birth weight under its own concept, not the mother\'s weight (LE-342)', () => {
    const birth = question(schemas['3. Third Stage of Labor and Delivery'], 'birth_weight').questionOptions.concept;
    const mother = question(schemas['Triage Form'], 'weight').questionOptions.concept;
    expect(birth).not.to.eq(mother);
    expect(birth, 'same concept as Newborn PNC').to.eq(question(schemas['Newborn PNC'], 'birthWeight').questionOptions.concept);
  });

  it('refuses a value outside a concept\'s limits (LE-649, hours of skin-to-skin contact)', () => {
    const schema = schemas['Kangaroo Mother Care Daily Record'];
    [24, 25, -1].forEach((hours) => {
      saveAs(userFor('Nurse'), schema, patients.baby!, [obs(schema, 'skin_to_skin_hours', hours)]).then(({ status }) => {
        if (hours === 24) expect(status, '24 hours').to.eq(201);
        else expect(status, `${hours} hours`).to.eq(400);
      });
    });
  });

  it('closes a referral by editing the same record (LE-648)', () => {
    const schema = schemas.Referral;
    const nurse = userFor('Nurse');
    ['Routine', 'Emergency'].forEach((urgency) => {
      saveAs(nurse, schema, patients.woman!, [
        obs(schema, 'urgency', answer(schema, 'urgency', urgency)),
        obs(schema, 'receiving_facility', 'Synthetic Hospital'),
        obs(schema, 'referral_reason', 'QA referral'),
      ]).then(({ status, body }) => {
        expect(status, `${urgency} referral`).to.eq(201);
        const encounter = body.uuid;
        api(nurse, 'POST', `${REST}/encounter/${encounter}`, {
          obs: [obs(schema, 'referral_outcome', 'Seen and returned'), obs(schema, 'closed_date', day())],
        }).its('status').should('eq', 200);
        savedObs(encounter).then((stored) => {
          const paths = stored.map(({ formFieldPath }) => formFieldPath);
          ['urgency', 'receiving_facility', 'referral_reason', 'referral_outcome', 'closed_date'].forEach((id) =>
            expect(paths, `${urgency} ${id}`).to.include(`rfe-forms-${id}`));
          expect(valueOf(stored.find((row) => row.formFieldPath === 'rfe-forms-referral_outcome'))).to.eq('Seen and returned');
        });
      });
    });
  });

  it('stores primary and secondary diagnoses with the OPD encounter for the Nurse (LE-349)', () => {
    const schema = schemas['OPD Consultation Form'];
    const nurse = userFor('Nurse');
    asAdmin('GET', `${REST}/concept?q=malaria&v=custom:(uuid,display,conceptClass:(display))&limit=50`).then(({ body }) => {
      const picks = body.results.filter((row: { conceptClass: { display: string } }) => row.conceptClass.display === 'Diagnosis').slice(0, 2);
      expect(picks, 'two malaria diagnoses in the dictionary').to.have.length(2);
      const context = patients.woman!;
      api(nurse, 'POST', `${REST}/encounter`, {
        patient: context.patient, visit: context.visit, location: context.location,
        encounterType: schema.encounterType, form: schema.uuid, encounterDatetime: now(-20),
        obs: [
          obs(schema, 'presentingComplaint', 'QA complaint'),
          obs(schema, 'fever', answer(schema, 'fever', 'Yes')),
          obs(schema, 'malariaRdt', answer(schema, 'malariaRdt', 'Positive')),
        ],
        diagnoses: picks.map((pick: { uuid: string }, index: number) => ({
          patient: context.patient, diagnosis: { coded: pick.uuid }, certainty: 'PROVISIONAL', rank: index + 1,
        })),
      }).then(({ status, body: saved }) => {
        expect(status).to.eq(201);
        asAdmin('GET', `${REST}/encounter/${saved.uuid}?v=custom:(diagnoses:(rank,certainty,diagnosis:(coded:(uuid))))`).then(({ body: stored }) => {
          expect(stored.diagnoses.map((row: { rank: number; diagnosis: { coded: { uuid: string } } }) => [row.rank, row.diagnosis.coded.uuid]).sort())
            .to.deep.eq(picks.map((pick: { uuid: string }, index: number) => [index + 1, pick.uuid]).sort());
        });
      });
    });
  });

  it('offers the usable causes of death (LE-348)', () => {
    asAdmin('GET', `${REST}/systemsetting?q=concept.causeOfDeath&v=full`).then(({ body }) => {
      asAdmin('GET', `${REST}/concept/${body.results[0].value}?v=custom:(uuid,answers:(uuid,display))`).then(({ body: cause }) => {
        const names = cause.answers.map((row: { display: string }) => row.display).join(' | ');
        expect(cause.answers.length, names).to.be.at.least(24);
        [/maternal/i, /neonatal/i, /malnutrition/i, /malaria/i, /stroke|cerebrovascular/i, /diabetes/i, /chronic obstructive pulmonary|chronic lung/i, /cervi/i, /breast/i]
          .forEach((pattern) => expect(names).to.match(pattern));
      });
    });
  });
});

describe('Treatment programmes', () => {
  const PROGRAMMES = [
    { ticket: 'LE-350', name: 'Nutrition Treatment', exits: 5, starts: 3 },
    { ticket: 'LE-646', name: 'Non-communicable Diseases', exits: 3, starts: 1 },
    { ticket: 'LE-649', name: 'Kangaroo Mother Care', exits: 4, starts: 1 },
  ];
  type State = { uuid: string; initial: boolean; terminal: boolean; concept: { display: string } };

  PROGRAMMES.forEach(({ ticket, name, exits, starts }) => {
    it(`enrols in ${name}, starts care, and closes the enrolment at each exit (${ticket})`, () => {
      asAdmin('GET', `${REST}/program?v=custom:(uuid,name,retired,allWorkflows:(uuid,states:(uuid,initial,terminal,concept:(display))))&limit=100`).then(({ body }) => {
        const programme = body.results.find((row: { name: string; retired: boolean }) => row.name === name && !row.retired);
        expect(programme, name).to.exist;
        expect(programme.allWorkflows, 'one workflow').to.have.length(1);
        const states: Array<State> = programme.allWorkflows[0].states;
        expect(states.filter(({ initial }) => initial), 'states to start in').to.have.length(starts);
        const terminal = states.filter((state) => state.terminal);
        expect(terminal, 'exits').to.have.length(exits);
        const first = states.find(({ initial }) => initial)!;
        terminal.forEach((exit) => {
          patientWithVisit('F', day(-200)).then(({ patient }) => {
            asAdmin('POST', `${REST}/programenrollment`, {
              patient, program: programme.uuid, dateEnrolled: now(-86400 * 3),
              states: [{ state: first.uuid, startDate: day(-3) }],
            }).then(({ status, body: enrolment }) => {
              expect(status).to.eq(201);
              asAdmin('POST', `${REST}/programenrollment/${enrolment.uuid}`, { states: [{ state: exit.uuid, startDate: day() }] });
              asAdmin('GET', `${REST}/programenrollment/${enrolment.uuid}?v=custom:(dateCompleted,states:(state:(uuid),endDate))`).then(({ body: saved }) => {
                expect(saved.states.map((row: { state: { uuid: string } }) => row.state.uuid), exit.concept.display).to.include(exit.uuid);
                expect(saved.dateCompleted, `${exit.concept.display} completes the enrolment`).not.to.be.null;
              });
            });
            voidPatient(patient);
          });
        });
      });
    });
  });
});
