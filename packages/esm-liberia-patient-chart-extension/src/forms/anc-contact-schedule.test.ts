import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { loadEncounters } from '../immunizations/load-history.ts';
import { ANC_CONTACT_WEEKS, ancContactHistory, ancContactScheduleText, type AncContact } from './anc-contact-schedule.ts';

const config = { ancInitialEncounterTypeUuid: 'initial', thirdStageFormUuid: 'third', ancNationalFormName: '1. ANC Form' };
const concepts = { gestationalAge: ['ga', 'old-ga'], lmp: ['lmp'] };
const encounter = (uuid: string, type: string, datetime: string, obs: Array<[string, string | number]> = [], more = {}) => ({
  uuid, encounterDatetime: datetime, encounterType: { uuid: type }, form: { uuid: `${type}-form`, name: type },
  obs: obs.map(([concept, value]) => ({ concept: { uuid: concept }, value })), ...more,
});
const delivery = (datetime: string) => encounter(`delivery-${datetime}`, 'labour', datetime, [], { form: { uuid: 'third', name: 'Third' } });
const history = (encounters: ReturnType<typeof encounter>[], visitDate = '2026-12-28', editingEncounterUuid = '') =>
  ancContactHistory({ encounters, config, followUpEncounterTypeUuid: 'followup', concepts, visitDate, editingEncounterUuid });
const text = (enteredWeeks: number | null, before: AncContact[] = [], enteredLmp: string | null = null) =>
  ancContactScheduleText({ visitDate: '2026-12-28', enteredWeeks, enteredLmp, history: { before, after: [] } });
const nextDue = (value: string) => value.split('\n').at(-1);

describe('ancContactHistory', () => {
  it('reads both gestational age concepts and leaves out voided and other encounters', () => {
    const { before } = history([
      encounter('b', 'followup', '2026-11-02T09:00:00.000+0000', [['old-ga', 16]]),
      encounter('a', 'initial', '2026-10-05T09:00:00.000+0000', [['ga', 12], ['lmp', '2026-07-12T00:00:00.000+0000']]),
      encounter('v', 'followup', '2026-11-09T09:00:00.000+0000', [], { voided: true }),
      encounter('o', 'outpatient', '2026-11-10T09:00:00.000+0000', [['ga', 17]]),
    ]);
    assert.deepEqual(before.map((item) => [item.date, item.weeks, item.lmp]), [['2026-10-05', 12, '2026-07-12'], ['2026-11-02', 16, null]]);
  });

  it('keeps an old visit in its own pregnancy when it is edited later', () => {
    const encounters = [
      delivery('2025-01-10T09:00:00.000+0000'),
      encounter('a', 'initial', '2025-10-05T09:00:00.000+0000'),
      encounter('b', 'followup', '2026-03-02T09:00:00.000+0000'),
      // The delivery is on the day of the last visit.
      delivery('2026-03-02T20:00:00.000+0000'),
      encounter('c', 'initial', '2026-10-05T09:00:00.000+0000'),
    ];
    const dates = (items: AncContact[]) => items.map((item) => item.date);
    const edited = history(encounters, '2026-03-02', 'b');
    assert.deepEqual([dates(edited.before), dates(edited.after)], [['2025-10-05'], []]);
    const first = history(encounters, '2025-10-05', 'a');
    assert.deepEqual([dates(first.before), dates(first.after)], [[], ['2026-03-02']]);
  });
});

describe('ancContactScheduleText', () => {
  it('gives the next contact week for every week of pregnancy', () => {
    for (let week = 0; week <= 45; week += 1) {
      const next = ANC_CONTACT_WEEKS.find((contact) => contact > week);
      assert.ok(nextDue(text(week))?.startsWith(next ? `Next contact due: ${next} weeks, about ` : 'Next contact due: none.'), String(week));
    }
  });

  it('dates the contact from the LMP to the day', () => {
    // 19 weeks and 6 days: the 20-week contact is tomorrow.
    assert.equal(nextDue(text(null, [], '2026-08-11')), 'Next contact due: 20 weeks, on 29 Dec 2026.');
    assert.equal(nextDue(text(null, [], '2026-08-10')), 'Next contact due: 26 weeks, on 8 Feb 2027.');
  });

  it('does not use an LMP after the visit or too old for this pregnancy', () => {
    assert.match(text(null, [], '2027-01-02'), /not known[^]*The LMP is after this visit[^]*not known without/);
    assert.match(text(null, [], '2026-02-10'), /45 weeks and 6 days, worked out from the LMP/);
    assert.match(text(null, [], '2026-02-09'), /not known[^]*more than 45 weeks[^]*not known without/);
  });

  it('counts two forms on one day as one visit', () => {
    const contact = { date: '2026-12-01', form: 'ANC', weeks: 20, lmp: null };
    const both = text(23, [{ ...contact, weeks: null }, contact]);
    assert.equal(both.match(/^- 1 Dec 2026, 20 weeks$/gm)?.length, 1);
    assert.match(both, /More than one visit for the 20-week contact \(20 to 25 weeks\): 1 Dec 2026, this visit\./);
  });

  it('treats a gestational age the form refuses as unknown, and says when there is no visit date', () => {
    assert.match(text(46), /not known/);
    assert.match(text(Number.NaN), /not known/);
    assert.match(ancContactScheduleText({ visitDate: '', enteredWeeks: 20, enteredLmp: null, history: null }), /visit date is not known/);
  });
});

it('reads every page of the visits', async () => {
  const pages: Record<string, object> = {
    '/ws/rest/v1/encounter?patient=p': { results: [{ uuid: 'a' }], links: [{ rel: 'next', uri: 'http://server/openmrs/ws/rest/v1/encounter?patient=p&startIndex=100' }] },
    '/ws/rest/v1/encounter?patient=p&startIndex=100': { results: [{ uuid: 'b' }] },
  };
  const all = await loadEncounters('/ws/rest/v1/encounter?patient=p', async (url) => pages[url]);
  assert.deepEqual(all.map((item) => item.uuid), ['a', 'b']);
});
