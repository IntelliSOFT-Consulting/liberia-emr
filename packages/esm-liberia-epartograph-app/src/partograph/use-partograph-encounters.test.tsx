import React from 'react';
import { SWRConfig } from 'swr';
import { renderHook, waitFor } from '@testing-library/react';
import { openmrsFetch, useConfig } from '@openmrs/esm-framework';
import { T0, config, encounter, obs } from '../testing/labour';
import { getNumericObsValue, usePartographEncounters, type PartographEncounter } from './use-partograph-encounters';

jest.mock('@openmrs/esm-patient-common-lib', () => ({ usePatientChartStore: () => ({}) }));

const admission = { uuid: 'admission-form', name: '1. First and Second Stage of Labor and Delivery' };
const thirdStage = { uuid: 'third-stage-form', name: '3. Third Stage of Labor and Delivery' };
const ancVisit = { uuid: 'anc-form', name: 'ANC Visit' };

/** What the hook makes of the patient's encounters. */
async function load(results: PartographEncounter[]) {
  (openmrsFetch as jest.Mock).mockResolvedValue({ data: { results } });
  const { result } = renderHook(() => usePartographEncounters('patient'), {
    wrapper: ({ children }) => <SWRConfig value={{ provider: () => new Map() }}>{children}</SWRConfig>,
  });
  await waitFor(() => expect(openmrsFetch).toHaveBeenCalled());
  await waitFor(() => expect(result.current.isLoading).toBe(false));
  return { ...result.current, times: result.current.encounters.map((e) => e.encounterDatetime) };
}

const timesOf = (...encounters: PartographEncounter[]) => encounters.map((e) => e.encounterDatetime);

beforeEach(() => {
  (openmrsFetch as jest.Mock).mockReset();
  (useConfig as jest.Mock).mockReturnValue(config);
});

describe('active labour', () => {
  it('starts at the first reading of 4 cm or more and sorts the entries', async () => {
    const latent = encounter(-4, { dilation: 3 });
    const start = encounter(0, { dilation: 4 });
    const later = encounter(2, { dilation: 6 });
    const labour = await load([later, latent, start]);
    expect(labour).toMatchObject({ hasActiveLabourDilation: true, t0: T0, isDelivered: false });
    expect(labour.times).toEqual(timesOf(start, later));
  });

  it('has not started below 4 cm', async () => {
    const labour = await load([encounter(0, { dilation: 3.5 })]);
    expect(labour).toMatchObject({ hasActiveLabourDilation: false, t0: undefined, encounters: [] });
  });

  it('can start from the admission form, and leaves other visits out', async () => {
    const admitted = encounter(0, { dilation: 5 }, admission);
    const labour = await load([admitted, encounter(1, { weight: 60 }, ancVisit)]);
    expect(labour).toMatchObject({ hasAdmissionEncounter: true, t0: T0 });
    expect(labour.times).toEqual(timesOf(admitted));
  });
});

describe('delivery', () => {
  const start = encounter(0, { dilation: 4 });
  const delivery = encounter(6, {}, thirdStage);

  it('ends the labour', async () => {
    const labour = await load([start, delivery]);
    expect(labour).toMatchObject({ isDelivered: true, deliveryEncounter: { uuid: delivery.uuid } });
    expect(labour.times).toEqual(timesOf(start));
  });

  it('of an earlier pregnancy does not end a new labour', async () => {
    const yearLater = encounter(9000, { dilation: 4 });
    const labour = await load([start, delivery, yearLater]);
    expect(labour).toMatchObject({ isDelivered: false, deliveryEncounter: undefined });
    expect(labour.times).toEqual(timesOf(yearLater));
  });

  it('of a second pregnancy keeps the first labour off the chart', async () => {
    const yearLater = encounter(9000, { dilation: 4 });
    const labour = await load([start, delivery, yearLater, encounter(9006, {}, thirdStage)]);
    expect(labour.isDelivered).toBe(true);
    expect(labour.times).toEqual(timesOf(yearLater));
  });
});

describe('getNumericObsValue', () => {
  it.each([
    [4.5, 4.5],
    ['10', 10],
    ['', null],
    ['not recorded', null],
  ])('reads %j as %j', (value, expected) => {
    expect(getNumericObsValue(obs('dilation', value))).toBe(expected);
  });

  it('is null without an observation', () => {
    expect(getNumericObsValue(undefined)).toBeNull();
  });
});
