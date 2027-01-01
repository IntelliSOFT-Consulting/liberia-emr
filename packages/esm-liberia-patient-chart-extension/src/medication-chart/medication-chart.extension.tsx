import React, { useCallback, useEffect, useRef } from 'react';
import useSWR from 'swr';
import { DataTableSkeleton, InlineNotification } from '@carbon/react';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import { failure, serverTime, type Chart, type Dose, type Saved } from './medication-chart.ts';
import MedicationChart from './medication-chart.component.tsx';

/** The Medication chart page of the patient chart (LE-710). */
const MedicationChartExtension: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const url = `${restBaseUrl}/liberiaemr/medicationchart/${encodeURIComponent(patientUuid)}`;
  const { data, error, mutate } = useSWR<Chart & { receivedAt: number }>(patientUuid ? url : null, (key: string) =>
    openmrsFetch<Chart>(key).then((response) => ({ ...response.data, receivedAt: Date.now() })),
  );
  const latest = useRef(data);
  useEffect(() => {
    latest.current = data;
  }, [data]);
  const serverNow = useCallback(
    () => (latest.current ? serverTime(latest.current, latest.current.receivedAt, Date.now()) : new Date()),
    [],
  );

  const save = async (body: object, old?: Dose): Promise<Saved> => {
    try {
      await openmrsFetch(old ? `${url}/dose/${encodeURIComponent(old.uuid)}/correction` : `${url}/dose`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body,
      });
      return { result: 'saved' };
    } catch (problem) {
      return failure(problem);
    }
  };

  if (error && (!data || isPermissionDenied(error))) {
    return (
      <InlineNotification
        kind="error"
        lowContrast
        hideCloseButton
        title={
          isPermissionDenied(error)
            ? t('chartNotAllowed', 'You do not have access to the medication chart.')
            : t('chartNotRead', 'The medication chart could not be read. This does not mean that no dose was given.')
        }
      />
    );
  }
  if (!data) return <DataTableSkeleton rowCount={4} columnCount={3} />;
  // The key puts a form away when another client is opened.
  return (
    <MedicationChart
      key={patientUuid}
      chart={data}
      isOld={Boolean(error)}
      serverNow={serverNow}
      save={save}
      onClosed={() => void mutate().catch(() => undefined)}
    />
  );
};

export default MedicationChartExtension;
