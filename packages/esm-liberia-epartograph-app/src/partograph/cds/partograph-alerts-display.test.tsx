import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { formatDatetime } from '@openmrs/esm-framework';
import { at, config, encounter } from '../../testing/labour';
import type { PartographEncounter } from '../use-partograph-encounters';
import PartographAlertsDisplay from './partograph-alerts-display.component';
import { usePartographAlerts } from './use-partograph-alerts';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (_key: string, fallback: string, values: Record<string, unknown> = {}) =>
      fallback.replace(/{{(\w+)}}/g, (_match, name) => String(values[name])),
  }),
}));

const Alerts = ({ encounters, isDelivered = false }: { encounters: PartographEncounter[]; isDelivered?: boolean }) => (
  <PartographAlertsDisplay alerts={usePartographAlerts(encounters, config, isDelivered)} config={config} />
);

const heartRate = (hours: number) => encounter(hours, { 'fetal-heart-rate': 140 });
const crossedAlert = [encounter(0, { dilation: 4 }), encounter(3, { dilation: 5 })];
const crossedAction = [encounter(0, { dilation: 4 }), encounter(5, { dilation: 4 })];
const setTime = (hours: number) => jest.setSystemTime(at(hours));
const dismiss = () => fireEvent.click(screen.getByRole('button', { name: /close/i }));

beforeEach(() => jest.useFakeTimers());
afterEach(() => jest.useRealTimers());

it.each([
  ['Labour Progress Requires Review', crossedAlert, 5, 3],
  ['Action Line Reached', crossedAction, 4, 5],
])('shows "%s" with its reading after an entry without dilatation', (title, labour, cm, readAt) => {
  setTime(readAt + 0.5);
  render(<Alerts encounters={[...labour, heartRate(readAt + 0.5)]} />);
  expect(screen.getByText(title)).toBeTruthy();
  const time = formatDatetime(at(readAt), { mode: 'wide' });
  expect(document.body.textContent).toContain(`Last dilatation reading: ${cm} cm, ${time}.`);
  expect(screen.queryByText('Labour Progress Normal')).toBeNull();
});

it('does not show the reading when labour is within the lines', () => {
  setTime(0);
  render(<Alerts encounters={[encounter(0, { dilation: 4 })]} />);
  expect(screen.getByText('Labour Progress Normal')).toBeTruthy();
  expect(document.body.textContent).not.toContain('Last dilatation reading');
});

describe('a dismissed warning', () => {
  const title = 'Action Line Reached';

  /** Shows the warning, dismisses it, then shows `next`. */
  function dismissThenShow(next: PartographEncounter[], isDelivered = false) {
    setTime(5);
    const { rerender } = render(<Alerts encounters={crossedAction} />);
    dismiss();
    expect(screen.queryByText(title)).toBeNull();
    rerender(<Alerts encounters={next} isDelivered={isDelivered} />);
  }

  it('stays away while nothing new is recorded, also when an update becomes due', () => {
    setTime(5);
    const { rerender } = render(<Alerts encounters={crossedAction} />);
    dismiss();
    setTime(6);
    rerender(<Alerts encounters={[...crossedAction]} />);
    expect(screen.queryByText(title)).toBeNull();
  });

  it('returns with the next entry, because the line is still crossed', () => {
    dismissThenShow([...crossedAction, heartRate(5.5)]);
    expect(screen.getByText(title)).toBeTruthy();
  });

  it('returns with a new reading that is still past the line', () => {
    dismissThenShow([...crossedAction, encounter(6, { dilation: 5 })]);
    expect(screen.getByText(title)).toBeTruthy();
  });

  it('returns when its reading is corrected and still past the line', () => {
    dismissThenShow([crossedAction[0], encounter(5, { dilation: 5 })]);
    expect(screen.getByText(title)).toBeTruthy();
  });

  it('gives way to the delivery notice', () => {
    dismissThenShow(crossedAction, true);
    expect(screen.queryByText(title)).toBeNull();
    expect(screen.getByText('Labour Concluded')).toBeTruthy();
  });
});
