import React, { useCallback, useEffect, useRef, useState } from 'react';
import useSWR from 'swr';
import { DataTableSkeleton, InlineNotification } from '@carbon/react';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import { failure, serverTime, type Chart, type Dose, type Saved } from './medication-chart.ts';
import MedicationChart from './medication-chart.component.tsx';

/** Another nurse can record meanwhile. A tab in the background does not ask. */
const READ_EVERY_MS = 60_000;

type ReadChart = Chart & { receivedAt: number };

/** The Medication chart page of the patient chart (LE-710). */
const MedicationChartExtension: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const url = `${restBaseUrl}/liberiaemr/medicationchart/${encodeURIComponent(patientUuid)}`;
  // Kept here, because the error of SWR is not set by every way of reading.
  const [isOld, setIsOld] = useState(false);
  const read = useCallback(async (key: string): Promise<ReadChart> => {
    try {
      const response = await openmrsFetch<Chart>(key);
      setIsOld(false);
      return { ...response.data, receivedAt: Date.now() };
    } catch (problem) {
      setIsOld(true);
      throw problem;
    }
  }, []);
  const { data, error, mutate } = useSWR<ReadChart>(patientUuid ? url : null, read, { refreshInterval: READ_EVERY_MS });
  /** Does not use a reading that was under way: it may have started before the save. */
  const readAgain = async () => {
    try {
      await mutate(await read(url), { revalidate: false });
    } catch {
      // The page says that what it shows is old.
    }
  };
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
      isOld={isOld}
      serverNow={serverNow}
      save={save}
      readAgain={readAgain}
    />
  );
};

export default MedicationChartExtension;
