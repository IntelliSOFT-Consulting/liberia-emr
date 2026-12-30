import React, { useMemo } from 'react';
import { DataTableSkeleton, InlineNotification } from '@carbon/react';
import { fhirBaseUrl, openmrsFetch, restBaseUrl, useConfig } from '@openmrs/esm-framework';
import { CardHeader, EmptyState } from '@openmrs/esm-patient-common-lib';
import { useTranslation } from 'react-i18next';
import useSWR from 'swr';
import { clinicalDate } from '../immunizations/clinical-date';
import NoAccessCard from '../restricted-summary/no-access-card.component';
import { isPermissionDenied } from '../restricted-summary/permission';
import { indexTables, isUnderFive, readMeasurements, type Child } from './growth';
import GrowthChart from './growth-chart.component';
import type { GrowthConfig } from './growth-config';
import { loadObservations, observationUrl } from './load-growth-data';
import { loadGrowthTables } from './who-tables';
import styles from './growth-chart.scss';

interface PersonAnswer {
  data: { person?: { gender?: string; birthdate?: string | null; birthdateEstimated?: boolean } };
}

interface GrowthChartExtensionProps {
  patientUuid: string;
  patient?: fhir.Patient;
}

/**
 * On the Vitals & Biometrics page, for a child under 5 only. Who sees it is set as for the vitals and
 * biometrics widgets, by the Get Observations condition in config-national.json.
 */
const GrowthChartExtension: React.FC<GrowthChartExtensionProps> = ({ patientUuid, patient }) => {
  const { t } = useTranslation();
  const { growthChart: config } = useConfig<{ growthChart: GrowthConfig }>();
  const today = clinicalDate(new Date().toISOString());
  // Enough to leave older patients alone without a request. FHIR shortens an estimated date to its year or month.
  const birthYear = Number(patient?.birthDate?.slice(0, 4));
  const mayBeUnderFive = Boolean(patientUuid) && birthYear >= Number(today.slice(0, 4)) - 5;

  const person = useSWR<PersonAnswer, Error>(
    mayBeUnderFive
      ? `${restBaseUrl}/patient/${patientUuid}?v=custom:(uuid,person:(gender,birthdate,birthdateEstimated))` : null,
    (url: string) => openmrsFetch(url) as unknown as Promise<PersonAnswer>,
  );
  const { gender, birthdate, birthdateEstimated } = person.data?.data?.person ?? {};
  const birthDate = birthdate?.slice(0, 10);
  const underFive = Boolean(birthDate && isUnderFive(birthDate, today));

  const tables = useSWR(underFive ? 'liberia-who-growth-tables' : null, async () => indexTables(await loadGrowthTables()), {
    revalidateOnFocus: false, revalidateOnReconnect: false,
  });
  const url = observationUrl(fhirBaseUrl, patientUuid, [
    config.weightConceptUuid, config.heightConceptUuid, config.birthWeightConceptUuid,
    config.headCircumferenceConceptUuid, config.oedemaConceptUuid,
  ]);
  const observations = useSWR(
    underFive ? ['liberia-growth-observations', url] : null,
    () => loadObservations(url, async (page) => (await openmrsFetch(page)).data),
    { refreshInterval: 30_000 },
  );

  const measurements = useMemo(
    () => observations.data && readMeasurements(observations.data, config), [observations.data, config]);
  const child = useMemo<Child>(() => ({
    sex: gender === 'M' || gender === 'F' ? gender : null,
    birthDate: birthdateEstimated === false && birthDate ? birthDate : null,
  }), [gender, birthDate, birthdateEstimated]);

  if (!mayBeUnderFive || (person.data && !underFive)) {
    return null;
  }
  const title = t('growthChart', 'Growth chart');
  const error = person.error ?? observations.error ?? tables.error;
  if (error) {
    return isPermissionDenied(error) ? <NoAccessCard title={title} /> : (
      <div className={styles.widget}>
        <CardHeader title={title}>{null}</CardHeader>
        <div className={styles.body}>
          <InlineNotification
            kind="error" lowContrast hideCloseButton
            title={t('growthLoadFailed', 'The growth chart could not be loaded')}
            subtitle={t('growthLoadFailedDetail', 'Measurements may be recorded that are not shown here. Reload the page to try again.')}
          />
        </div>
      </div>
    );
  }
  if (!measurements || !tables.data) {
    return <DataTableSkeleton columnCount={4} rowCount={4} showHeader={false} showToolbar={false} />;
  }
  if (!measurements.length) {
    return <EmptyState headerTitle={title} displayText={t('growthMeasurements', 'growth measurements')} />;
  }
  return (
    <GrowthChart
      child={child}
      measurements={measurements}
      tables={tables.data}
      withHeadCircumference={Boolean(config.headCircumferenceConceptUuid)}
    />
  );
};

export default GrowthChartExtension;
