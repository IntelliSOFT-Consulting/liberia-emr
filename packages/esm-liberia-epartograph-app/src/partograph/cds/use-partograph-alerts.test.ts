import { renderHook } from '@testing-library/react';
import { configSchema } from '../../config-schema';
import { T0, at, config, encounter, shippedAlertLine } from '../../testing/labour';
import type { PartographEncounter } from '../use-partograph-encounters';
import { generateActionLinePoints, generateAlertLinePoints, usePartographAlerts } from './use-partograph-alerts';

// These tests record what the partograph does today, so that a later change cannot move a line or a
// rule unnoticed. They are not a clinical sign-off of the rules.

const { startDilationCm, cmPerHour, actionLineOffsetHours } = shippedAlertLine;

/** The alert state seen `minutesLater` after the last of the encounters. */
function assess(encounters: PartographEncounter[], minutesLater = 0, isDelivered = false) {
  const last = encounters[encounters.length - 1];
  jest.setSystemTime(new Date(last?.encounterDatetime ?? T0).getTime() + minutesLater * 60_000);
  return renderHook(() => usePartographAlerts(encounters, config, isDelivered)).result.current;
}

/** The state when dilatation was 4 cm at T0 and is `cm` after `hours`. */
const statusAt = (hours: number, cm: number) =>
  assess([encounter(0, { dilation: 4 }), encounter(hours, { dilation: cm })]).status;

beforeEach(() => jest.useFakeTimers());
afterEach(() => jest.useRealTimers());

describe('line settings', () => {
  it('ships 4 cm, 1 cm per hour and an action line 4 hours to the right', () => {
    expect(shippedAlertLine).toMatchObject({ startDilationCm: 4, cmPerHour: 1, actionLineOffsetHours: 4 });
  });

  it('falls back to the same settings when the configuration sets none', () => {
    expect(configSchema.alertLine.startDilationCm._default).toBe(4);
    expect(configSchema.alertLine.cmPerHour._default).toBe(1);
    expect(configSchema.alertLine.actionLineOffsetHours._default).toBe(4);
  });
});

describe('line geometry', () => {
  it('draws the alert line from 4 cm at T0 to 10 cm six hours later', () => {
    expect(generateAlertLinePoints(T0, startDilationCm, cmPerHour)).toEqual([
      { x: at(0), y: 4 },
      { x: at(6), y: 10 },
    ]);
  });

  it('draws the action line parallel to it, four hours to the right', () => {
    expect(generateActionLinePoints(T0, startDilationCm, cmPerHour, actionLineOffsetHours)).toEqual([
      { x: at(4), y: 4 },
      { x: at(10), y: 10 },
    ]);
  });

  it('follows the configured start, slope and offset', () => {
    expect(generateAlertLinePoints(T0, 5, 0.5)).toEqual([
      { x: at(0), y: 5 },
      { x: at(10), y: 10 },
    ]);
    expect(generateActionLinePoints(T0, 5, 0.5, 2)).toEqual([
      { x: at(2), y: 5 },
      { x: at(12), y: 10 },
    ]);
  });
});

describe('progress against the lines', () => {
  it.each([
    // hours after T0, dilatation (cm), state
    [0.5, 4.5, 'normal'], // on the alert line
    [2, 7, 'normal'], // left of it
    [2, 6, 'normal'], // on it
    [2, 5.9, 'alert'], // just right of it
    [3.9, 4, 'alert'], // the action line has not started
    [4, 4, 'action'], // the action line starts at 4 cm
    [4, 4.1, 'alert'], // just left of the action line
    [6, 10, 'normal'], // full dilatation where the alert line ends
    [6, 9, 'alert'],
    [6, 6.1, 'alert'],
    [6, 6, 'action'], // on the action line
    [6, 5, 'action'], // right of it
    [9, 10, 'normal'], // the alert line stays at 10 cm
    [9, 9, 'action'],
  ])('%s h after T0 at %s cm is %s', (hours, cm, expected) => {
    expect(statusAt(hours, cm)).toBe(expected);
  });

  it('is action at full dilatation from ten hours after T0, where the action line ends', () => {
    expect(statusAt(9.9, 10)).toBe('normal');
    expect(statusAt(10, 10)).toBe('action');
  });

  it('gives the numbers it compared', () => {
    expect(assess([encounter(0, { dilation: 4 }), encounter(3, { dilation: 6 })], 10)).toEqual({
      status: 'alert',
      t0: T0,
      currentDilationCm: 6,
      dilationReadAt: at(3),
      alertLineDilationAtNow: 7,
      isAssessmentDue: false,
      minutesSinceLastEntry: 10,
      lastEntryAt: at(3),
    });
  });

  it('stays normal for the DAK document labour: 5 cm on admission, 10 cm four hours later', () => {
    expect(assess([encounter(0, { dilation: 5 }), encounter(4, { dilation: 10 })]).status).toBe('normal');
  });
});

describe('where the lines start', () => {
  it('has no state before dilatation reaches 4 cm', () => {
    expect(assess([])).toEqual({ status: 'none', isAssessmentDue: false });
    expect(assess([encounter(0, { dilation: 3.9 })], 60)).toEqual({ status: 'none', isAssessmentDue: false });
  });

  it('starts at the first reading of 4 cm or more, not at the first entry', () => {
    expect(assess([encounter(-3, { dilation: 2 }), encounter(0, { dilation: 4 })]).t0).toEqual(T0);
  });

  it('starts at 4 cm even when the first reading is higher', () => {
    const labour = (cm: number) => [encounter(0, { dilation: 7 }), encounter(3, { dilation: cm })];
    expect(assess(labour(7))).toMatchObject({ status: 'normal', alertLineDilationAtNow: 7 });
    expect(assess(labour(6.9)).status).toBe('alert');
  });
});

describe('update due', () => {
  const labour = [encounter(0, { dilation: 4 }), encounter(1, { dilation: 5 })];

  it('is due once more than 30 minutes have passed since the last entry', () => {
    expect(assess(labour, 30)).toMatchObject({ status: 'normal', isAssessmentDue: false });
    expect(assess(labour, 31)).toMatchObject({ status: 'due', isAssessmentDue: true });
  });

  it('does not hide an alert or action state', () => {
    const late = (hours: number) => [encounter(0, { dilation: 4 }), encounter(hours, { dilation: 4 })];
    expect(assess(late(2), 60)).toMatchObject({ status: 'alert', isAssessmentDue: true });
    expect(assess(late(5), 60)).toMatchObject({ status: 'action', isAssessmentDue: true });
  });

  it('compares the lines at the time of the reading, not at the present time', () => {
    expect(assess(labour, 600)).toMatchObject({ status: 'due', alertLineDilationAtNow: 5 });
  });
});

describe('entries without dilatation', () => {
  const heartRate = (hours: number) => encounter(hours, { 'fetal-heart-rate': 140 });
  const crossedAlert = [encounter(0, { dilation: 4 }), encounter(3, { dilation: 5 })];
  const crossedAction = [encounter(0, { dilation: 4 }), encounter(5, { dilation: 4 })];
  const withinLines = [encounter(0, { dilation: 4 }), encounter(1, { dilation: 6 })];

  it.each([
    ['alert', crossedAlert, 3],
    ['action', crossedAction, 5],
  ])('keep the %s state, due or not, and the time of its reading', (status, labour, readAt) => {
    const entries = [...labour, heartRate(readAt + 0.5), heartRate(readAt + 1)];
    expect(assess(entries, 10)).toMatchObject({
      status,
      dilationReadAt: at(readAt),
      isAssessmentDue: false,
      minutesSinceLastEntry: 10, // from the last entry of any kind
    });
    expect(assess(entries, 31)).toMatchObject({ status, dilationReadAt: at(readAt), isAssessmentDue: true });
  });

  it('are normal, then due, after a reading within the lines', () => {
    const entries = [...withinLines, heartRate(1.5)];
    expect(assess(entries, 30).status).toBe('normal');
    expect(assess(entries, 31).status).toBe('due');
  });

  it('do not move a reading towards the lines as time passes', () => {
    // 6 cm would be past the action line at 7 h, but it was read at 1 h.
    expect(assess([...withinLines, heartRate(7)])).toMatchObject({ status: 'normal', currentDilationCm: 6 });
    // An alert state does not turn into an action state either.
    expect(assess([...crossedAlert, heartRate(8)]).status).toBe('alert');
  });

  it('give way to a new reading', () => {
    expect(assess([...crossedAction, heartRate(5.5), encounter(6, { dilation: 10 })]).status).toBe('normal');
    expect(assess([...crossedAlert, heartRate(3.5), encounter(7, { dilation: 6 })]).status).toBe('action');
  });

  it('do not bring a state back after delivery', () => {
    expect(assess([...crossedAction, heartRate(5.5)], 60, true).status).toBe('delivered');
  });

  it('give no state when dilatation was never recorded', () => {
    expect(assess([heartRate(0), heartRate(1)], 60)).toEqual({ status: 'none', isAssessmentDue: false });
  });

  it('include one whose dilatation cannot be read as a number', () => {
    expect(assess([...crossedAction, encounter(5.5, { dilation: '' })]).status).toBe('action');
  });
});

describe('corrected and same-time readings', () => {
  const start = encounter(0, { dilation: 4 });

  it('uses the corrected value of an edited reading', () => {
    expect(assess([start, encounter(5, { dilation: 5 })]).status).toBe('action');
    expect(assess([start, encounter(5, { dilation: 9 })]).status).toBe('normal');
  });

  it('returns to the reading before one that was voided', () => {
    // The server leaves a voided observation out of its encounter.
    const labour = [start, encounter(3, { dilation: 5 }), encounter(4, {})];
    expect(assess(labour)).toMatchObject({ status: 'alert', currentDilationCm: 5, dilationReadAt: at(3) });
  });

  it('keeps the reading when another entry has the same time, in either order', () => {
    const reading = encounter(5, { dilation: 4 });
    const other = encounter(5, { 'fetal-heart-rate': 140 });
    expect(assess([start, reading, other]).status).toBe('action');
    expect(assess([start, other, reading]).status).toBe('action');
  });

  it('uses the lower of two readings at the same time, in either order', () => {
    const low = encounter(5, { dilation: 5 });
    const high = encounter(5, { dilation: 9 });
    expect(assess([start, low, high])).toMatchObject({ status: 'action', currentDilationCm: 5 });
    expect(assess([start, high, low])).toMatchObject({ status: 'action', currentDilationCm: 5 });
  });

  it('ignores latent-phase readings, before T0 or at the same time', () => {
    const latent = encounter(0, { dilation: 3 });
    const before = encounter(-6, { dilation: 2 });
    expect(assess([before, start, latent])).toMatchObject({ status: 'normal', t0: T0, currentDilationCm: 4 });
    expect(assess([before, latent, start])).toMatchObject({ status: 'normal', t0: T0, currentDilationCm: 4 });
  });

  it('compares a reading below 4 cm taken after T0', () => {
    expect(assess([start, encounter(1, { dilation: 3 })])).toMatchObject({ status: 'alert', currentDilationCm: 3 });
  });
});

it('gives no progress state once delivery is recorded', () => {
  const crossedAction = [encounter(0, { dilation: 4 }), encounter(6, { dilation: 5 })];
  expect(assess(crossedAction, 60, true)).toEqual({ status: 'delivered', isAssessmentDue: false });
});
