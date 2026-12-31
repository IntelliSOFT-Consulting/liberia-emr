import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { decideTtGate, recordedTetanusText, ttCalendarDate, TT_HISTORY_DISAGREES } from './anc-tt.ts';
import type { FhirImmunization, NationalEncounter } from './history.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';

const moduleName = '@liberiaemr/esm-liberia-patient-chart-extension';
const patientUuid = 'patient-1';

function propertiesOf(text: string) {
  const parsed = new Map<string, string>();
  for (const line of text.split('\n')) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#') || !trimmed.includes('=')) continue;
    const separator = trimmed.indexOf('=');
    parsed.set(trimmed.slice(0, separator).trim(), trimmed.slice(separator + 1).trim());
  }
  return parsed;
}

function resolveTokens(value: unknown, parsed: Map<string, string>): unknown {
  if (typeof value === 'string') {
    return value.replace(/\$\{([^}]+)\}/g, (_match, name: string) => {
      const resolved = parsed.get(name);
      if (!resolved) throw new Error(`Unresolved ${name}`);
      return resolved;
    });
  }
  if (Array.isArray(value)) return value.map((item) => resolveTokens(item, parsed));
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, resolveTokens(item, parsed)]));
  }
  return value;
}

const properties = propertiesOf(readFileSync(new URL(
  '../../../../content-packages/content-liberia-national/configuration/variables.properties',
  import.meta.url,
), 'utf8'));
const frontendConfig = JSON.parse(readFileSync(new URL(
  '../../../../content-packages/content-liberia-national/configuration/frontend_configuration/config-national.json',
  import.meta.url,
), 'utf8'));
const national = resolveTokens(
  frontendConfig[moduleName].routineImmunizations,
  properties,
) as SequenceIdentityConfig;

function td(id: 'TD1' | 'TD2' | 'TD3' | 'TD4' | 'TD5') {
  return national.vaccineConceptUuids[id];
}

function tt(id: 'TD1' | 'TD2' | 'TD3' | 'TD4' | 'TD5') {
  return national.ancTtConceptUuids[id];
}

function fhirDose(conceptUuid: string, date: string, id: string): FhirImmunization {
  return {
    resourceType: 'Immunization', id, status: 'completed',
    patient: { reference: `Patient/${patientUuid}` },
    vaccineCode: { coding: [{ code: conceptUuid }] },
    occurrenceDateTime: date,
  };
}

function tdEncounter(conceptUuid: string, datetime: string, id = `imm-${conceptUuid}-${datetime}`): NationalEncounter {
  return {
    uuid: id, patient: { uuid: patientUuid },
    form: { uuid: national.nationalFormUuids[national.nationalFormUuids.length - 1] },
    encounterDatetime: datetime,
    obs: [{ uuid: `${id}-obs`, concept: { uuid: national.vaccineQuestionUuid }, value: { uuid: conceptUuid } }],
  };
}

function ttEncounter(ttConceptUuid: string, date: string, id = `tt-${ttConceptUuid}-${date}`): NationalEncounter {
  return {
    uuid: id, patient: { uuid: patientUuid },
    form: { uuid: national.ancFormUuids[national.ancFormUuids.length - 1] },
    encounterDatetime: `${date}T09:00:00.000Z`,
    obs: [{ uuid: `obs-${id}`, concept: { uuid: ttConceptUuid }, value: date }],
  };
}

function gate(input: {
  canonicalDoseId: string;
  ttDate: string;
  fhir?: readonly FhirImmunization[];
  encounters?: readonly NationalEncounter[];
  editingEncounterUuid?: string;
  patientUuid?: string;
}) {
  return decideTtGate({
    patientUuid: input.patientUuid === undefined ? patientUuid : input.patientUuid,
    canonicalDoseId: input.canonicalDoseId,
    ttDate: input.ttDate,
    editingEncounterUuid: input.editingEncounterUuid,
    fhir: input.fhir ?? [],
    encounters: input.encounters ?? [],
    config: national,
  });
}

describe('ANC Date-of-TT save gate', () => {
  it('allows an empty date without reading the chart', () => {
    assert.equal(gate({ canonicalDoseId: 'TD1', ttDate: '' }), 'allowed');
    assert.equal(gate({ canonicalDoseId: 'TD1', ttDate: '', patientUuid: '' }), 'allowed');
  });

  it('is unresolved when the patient or canonical dose cannot be identified', () => {
    assert.equal(gate({ canonicalDoseId: 'TD1', ttDate: '2024-01-01', patientUuid: '' }), 'unresolved');
    assert.equal(gate({ canonicalDoseId: '', ttDate: '2024-01-01' }), 'unresolved');
    assert.equal(gate({ canonicalDoseId: 'OPV1', ttDate: '2024-01-01' }), 'unresolved');
  });

  it('allows the first time a dose is recorded', () => {
    assert.equal(gate({ canonicalDoseId: 'TD2', ttDate: '2024-01-01' }), 'allowed');
  });

  it('allows re-saving the same encounter with the same date (not a conflict)', () => {
    assert.equal(gate({
      canonicalDoseId: 'TD1',
      ttDate: '2024-01-01',
      encounters: [ttEncounter(tt('TD1'), '2024-01-01', 'this-encounter')],
    }), 'allowed');
  });

  it('flags a conflict when the new date disagrees with an existing Td record for the same dose', () => {
    assert.equal(gate({
      canonicalDoseId: 'TD1',
      ttDate: '2024-02-01',
      encounters: [tdEncounter(td('TD1'), '2024-01-01T10:00:00.000Z')],
    }), 'history-conflict');
  });

  it('flags a conflict against a dose recorded as a FHIR Immunization resource', () => {
    assert.equal(gate({
      canonicalDoseId: 'TD2',
      ttDate: '2024-02-01',
      fhir: [fhirDose(td('TD2'), '2024-01-15', 'fhir-td2')],
    }), 'history-conflict');
  });

  it('matches a FHIR-recorded dose on the same date without conflict', () => {
    assert.equal(gate({
      canonicalDoseId: 'TD2',
      ttDate: '2024-01-15',
      fhir: [fhirDose(td('TD2'), '2024-01-15', 'fhir-td2')],
    }), 'allowed');
  });

  it('does not treat the encounter being edited as existing history', () => {
    const current = ttEncounter(tt('TD3'), '2024-01-01', 'editing');
    assert.equal(gate({
      canonicalDoseId: 'TD3', ttDate: '2024-02-01',
      encounters: [current], editingEncounterUuid: 'editing',
    }), 'allowed');
    assert.equal(gate({
      canonicalDoseId: 'TD3', ttDate: '2024-02-01',
      encounters: [current],
    }), 'history-conflict');
  });

  it('lets a visit that holds one of two dates be corrected, and still refuses a changed date (LE-672)', () => {
    const here = ttEncounter(tt('TD1'), '2024-01-01', 'editing');
    const others = [ttEncounter(tt('TD1'), '2024-02-01'), tdEncounter(td('TD1'), '2024-03-01T10:00:00.000Z')];
    for (const encounters of [[here, others[0]], [here, others[1]], [here, ...others]]) {
      const run = (ttDate: string, extra = {}) =>
        gate({ canonicalDoseId: 'TD1', ttDate, encounters, editingEncounterUuid: 'editing', ...extra });
      assert.equal(run('2024-01-01'), 'allowed');
      assert.equal(run('2024-01-02'), 'history-conflict');
      assert.equal(run('2024-01-01', { editingEncounterUuid: '' }), 'history-conflict');
    }
    const unreadable = { ...ttEncounter(tt('TD1'), '2024-02-01', 'bad'), obs: [{ uuid: 'x', concept: { uuid: tt('TD1') }, value: 'not-a-date' }] };
    assert.equal(gate({
      canonicalDoseId: 'TD1', ttDate: '2024-01-01', encounters: [here, unreadable], editingEncounterUuid: 'editing',
    }), 'unresolved');
  });

  it('is unresolved when history itself cannot be reconciled', () => {
    const badDate: NationalEncounter = {
      uuid: 'bad', patient: { uuid: patientUuid },
      form: { uuid: national.ancFormUuids[national.ancFormUuids.length - 1] },
      encounterDatetime: '2024-01-01T09:00:00.000Z',
      obs: [{ uuid: 'bad-obs', concept: { uuid: tt('TD4') }, value: 'not-a-date' }],
    };
    assert.equal(gate({ canonicalDoseId: 'TD4', ttDate: '2024-02-01', encounters: [badDate] }), 'unresolved');
  });
});

describe('MCH ANC forms in the tetanus sequence', () => {
  const mchConfig = JSON.parse(readFileSync(new URL(
    '../../../../content-packages/content-liberia-mch/configuration/frontend_configuration/config-mch.json',
    import.meta.url,
  ), 'utf8'))[moduleName].routineImmunizations;
  const mchProperties = new Map([...properties, ...propertiesOf(readFileSync(new URL(
    '../../../../content-packages/content-liberia-mch/configuration/variables.properties',
    import.meta.url,
  ), 'utf8'))]);
  // Config layers merge objects and replace arrays.
  const facility: SequenceIdentityConfig = {
    ...national, ...(resolveTokens(mchConfig, mchProperties) as Partial<SequenceIdentityConfig>),
  };
  const onForm = (variable: string, doseId: 'TD1' | 'TD2' | 'TD3', date: string, uuid = variable): NationalEncounter => ({
    uuid, patient: { uuid: patientUuid }, form: { uuid: mchProperties.get(variable) },
    encounterDatetime: '2026-12-01T09:00:00.000Z',
    obs: [{ uuid: `${uuid}-obs`, concept: { uuid: tt(doseId) }, value: `${date}T00:00:00.000+0000` }],
  });
  const text = (encounters: readonly NationalEncounter[], fhir: readonly FhirImmunization[] = [], editingEncounterUuid = '') =>
    recordedTetanusText({ patientUuid, encounters, fhir, editingEncounterUuid, config: facility });

  it('keeps every national entry and adds every MCH version that asks TT dates, all as variables', () => {
    const nationalList = frontendConfig[moduleName].routineImmunizations.ancFormUuids;
    assert.deepEqual(mchConfig.ancFormUuids, [
      ...nationalList,
      '${var.form.anc-initial-visit.v1-4.uuid}', '${var.form.anc-initial-visit.v1-5.uuid}', '${var.form.anc-initial.uuid}',
      '${var.form.anc-follow-up-visit.v1-3.uuid}', '${var.form.anc-follow-up-visit.v1-4.uuid}', '${var.form.anc-followup.uuid}',
    ]);
    assert.deepEqual(Object.keys(mchConfig), ['ancFormUuids']);
  });

  it('counts a date from any ANC form, and shows a dose once when two records agree', () => {
    assert.equal(text([
      onForm('var.form.anc-national.uuid', 'TD1', '2024-03-05'),
      onForm('var.form.anc-initial.uuid', 'TD2', '2024-04-09'),
      onForm('var.form.anc-followup.uuid', 'TD3', '2024-11-20'),
      tdEncounter(td('TD2'), '2024-04-09T10:00:00.000Z'),
    ]), 'TT1: 5 Mar 2024\nTT2: 9 Apr 2024\nTT3: 20 Nov 2024');
  });

  it('refuses a different date for a dose saved on another MCH form', () => {
    const encounters = [onForm('var.form.anc-initial.uuid', 'TD1', '2024-03-05')];
    const decide = (ttDate: string) => decideTtGate({
      patientUuid, canonicalDoseId: 'TD1', ttDate, encounters, config: facility,
    });
    assert.equal(decide('2024-03-06'), 'history-conflict');
    assert.equal(decide('2024-03-05'), 'allowed');
  });

  it('shows nothing without history, leaves out the encounter being edited, and says when records disagree', () => {
    const initial = onForm('var.form.anc-initial.uuid', 'TD1', '2024-03-05', 'editing');
    assert.equal(text([]), '');
    assert.equal(text([initial], [], 'editing'), '');
    assert.equal(text([initial], [fhirDose(td('TD1'), '2024-03-07', 'fhir-td1')]), TT_HISTORY_DISAGREES);
  });

  it('reads the date question as the local calendar day it saves', () => {
    assert.equal(ttCalendarDate(new Date(2024, 2, 5)), '2024-03-05');
    assert.equal(ttCalendarDate('2024-03-05'), '2024-03-05');
    assert.equal(ttCalendarDate(null), '');
    assert.equal(decideTtGate({
      patientUuid, canonicalDoseId: 'TD1', ttDate: ttCalendarDate(new Date(NaN)), encounters: [], config: facility,
    }), 'unresolved');
  });
});
