import React from 'react';
import { render } from '@testing-library/react';
import { LineChart } from '@carbon/charts-react';
import { at, config, encounter } from '../../testing/labour';
import type { PartographEncounter } from '../use-partograph-encounters';
import CompositePartographChart from './composite-partograph-chart.component';

jest.mock('@carbon/charts-react', () => ({ LineChart: jest.fn(() => null), ScaleTypes: {} }));
jest.mock('react-i18next', () => ({ useTranslation: () => ({ t: (_key: string, fallback: string) => fallback }) }));

/** The [time, value] points drawn for one series. */
function drawn(encounters: PartographEncounter[], group: string) {
  render(<CompositePartographChart encounters={encounters} config={config} title="Dilatation" />);
  const { data } = (LineChart as unknown as jest.Mock).mock.lastCall[0];
  return data.filter((point) => point.group === group).map((point) => [point.key, point.value]);
}

const labour = [
  encounter(-2, { dilation: 3, descent: 5 }),
  encounter(0, { dilation: 4, descent: 4 }),
  encounter(2, { dilation: 7 }),
];

it('draws both lines from the first reading of 4 cm or more', () => {
  expect(drawn(labour, 'ALERT')).toEqual([
    [at(0), 4],
    [at(6), 10],
  ]);
  expect(drawn(labour, 'ACTION')).toEqual([
    [at(4), 4],
    [at(10), 10],
  ]);
});

it('plots dilatation from 4 cm and every descent reading', () => {
  expect(drawn(labour, 'Cervical Dilatation')).toEqual([
    [at(0), 4],
    [at(2), 7],
  ]);
  expect(drawn(labour, 'Fetal Head Descent')).toEqual([
    [at(-2), 5],
    [at(0), 4],
  ]);
});

it('draws no lines before 4 cm', () => {
  const latent = [encounter(0, { dilation: 3, descent: 5 })];
  expect(drawn(latent, 'ALERT')).toEqual([]);
  expect(drawn(latent, 'ACTION')).toEqual([]);
});
