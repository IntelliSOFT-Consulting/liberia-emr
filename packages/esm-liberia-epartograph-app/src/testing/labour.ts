import { readFileSync } from 'fs';
import { resolve } from 'path';
import type { EPartographConfig } from '../config-schema';
import type { ObsRep, PartographEncounter } from '../partograph/use-partograph-encounters';

/** The line settings that ship to facilities, read from the MCH content package. */
export const shippedAlertLine: EPartographConfig['alertLine'] = JSON.parse(
  readFileSync(
    resolve(
      __dirname,
      '../../../../content-packages/content-liberia-mch/configuration/frontend_configuration/config-mch.json',
    ),
    'utf8',
  ),
)['@liberiaemr/esm-liberia-epartograph-app'].alertLine;

export const config = {
  encounterTypeUuid: 'partograph-observation-type',
  deliveryEncounterTypeUuid: 'delivery-type',
  formUuid: 'partograph-form',
  thirdStageFormUuid: 'third-stage-form',
  firstAndSecondStageFormUuid: 'admission-form',
  concepts: {
    cervicalDilationUuid: 'dilation',
    descentOfHeadUuid: 'descent',
    contractionsPerTenMinutesUuid: 'contractions',
    contractionDurationUuid: 'contraction-duration',
    amnioticFluidUuid: 'amniotic-fluid',
    mouldingUuid: 'moulding',
    fetalHeartRateUuid: 'fetal-heart-rate',
  },
  alertLine: shippedAlertLine,
} as EPartographConfig;

/** When dilatation first reaches 4 cm in every test. */
export const T0 = new Date('2026-01-10T08:00:00.000Z');

/** The time `hours` after T0. */
export const at = (hours: number) => new Date(T0.getTime() + hours * 3_600_000);

export const obs = (concept: string, value: ObsRep['value']): ObsRep => ({
  uuid: `${concept}-obs`,
  concept: { uuid: concept, display: concept },
  value,
  display: String(value),
});

/** An encounter `hours` after T0, on the partograph form unless another form is given. */
export const encounter = (
  hours: number,
  values: Record<string, ObsRep['value']>,
  form = { uuid: 'partograph-form', name: '2. Partograph' },
): PartographEncounter => ({
  uuid: `${form.uuid}-${hours}`,
  encounterDatetime: at(hours).toISOString(),
  form,
  obs: Object.entries(values).map(([concept, value]) => obs(concept, value)),
});
