import React, { useCallback, useEffect, useRef, useState } from 'react';
import useSWR from 'swr';
import { DataTableSkeleton, InlineNotification } from '@carbon/react';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import { failure, serverTime, type Chart, type Dose, type Saved } from './medication-chart.ts';
import MedicationChart, { type Trouble } from './medication-chart.component.tsx';

/** Another nurse can record meanwhile. A tab in the background does not ask. */
const READ_EVERY_MS = 60_000;

/** After a failure. SWR by itself stops the regular reading then, and waits longer after each failure. */
const TRY_AGAIN_MS = 15_000;

/** The form does not stay locked longer than this after a save. */
const WAIT_FOR_CHART_MS = 10_000;

type ReadChart = Chart & { receivedAt: number };

/** The Medication chart page of the patient chart (LE-710). */
const MedicationChartExtension: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const url = `${restBaseUrl}/liberiaemr/medicationchart/${encodeURIComponent(patientUuid)}`;
  // Kept here, because the error of SWR is not set by every way of reading.
  const [trouble, setTrouble] = useState<Trouble>(null);
  // Readings are numbered. One that started before the last save cannot hold that record, so it decides nothing.
  const started = useRef(0);
  const tooEarly = useRef(0);
  const read = useCallback(async (key: string): Promise<ReadChart> => {
    started.current += 1;
    const reading = started.current;
    try {
      const response = await openmrsFetch<Chart>(key);
      if (reading > tooEarly.current) setTrouble(null);
      return { ...response.data, receivedAt: Date.now() };
    } catch (problem) {
      if (reading > tooEarly.current) setTrouble(isPermissionDenied(problem) ? 'refused' : 'failed');
      throw problem;
    }
  }, []);
  const { data, error, mutate } = useSWR<ReadChart>(patientUuid ? url : null, read, {
    refreshInterval: READ_EVERY_MS,
    onErrorRetry: (_error, _key, _config, revalidate) => void window.setTimeout(() => void revalidate(), TRY_AGAIN_MS),
  });
  /** True when the chart was read. One that comes later than the limit is still shown, and takes the warning away. */
  const readAgain = async (): Promise<boolean> => {
    tooEarly.current = started.current;
    let timer = 0;
    const tooLong = new Promise<boolean>((resolve) => {
      timer = window.setTimeout(() => {
        setTrouble('failed');
        resolve(false);
      }, WAIT_FOR_CHART_MS);
    });
    const done = read(url)
      .then((chart) => mutate(chart, { revalidate: false }))
      .then(
        () => true,
        () => false,
      );
    const isRead = await Promise.race([done, tooLong]);
    window.clearTimeout(timer);
    return isRead;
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

  if (error && !data) {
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
      trouble={trouble}
      serverNow={serverNow}
      save={save}
      readAgain={readAgain}
    />
  );
};

export default MedicationChartExtension;
