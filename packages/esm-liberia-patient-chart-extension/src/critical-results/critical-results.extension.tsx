import React from 'react';
import useSWR from 'swr';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { failure, type Saved } from '../medication-chart/medication-chart.ts';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import { type CriticalResults } from './critical-results.ts';
import { ConfirmedResults, OpenResults } from './critical-results.component.tsx';

const useCriticalResults = (patientUuid: string) => {
  const url = `${restBaseUrl}/liberiaemr/criticalresults/patient/${encodeURIComponent(patientUuid)}`;
  const { data, error, mutate } = useSWR<{ data: CriticalResults }>(patientUuid ? url : null, openmrsFetch, {
    // Asked again only while the alerts are on.
    refreshInterval: (latest) => (latest?.data.enabled ? 60_000 : 0),
  });
  return { url, data: data?.data, error, mutate };
};

/** Above every page of the patient chart (LE-720). */
export const OpenCriticalResults: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { url, data, error, mutate } = useCriticalResults(patientUuid);
  const confirm = async (uuid: string): Promise<Saved> => {
    try {
      await openmrsFetch(`${url}/result/${encodeURIComponent(uuid)}/seen`, { method: 'POST' });
      await mutate();
      return { result: 'saved' };
    } catch (problem) {
      const failed = failure(problem);
      await mutate();
      return failed;
    }
  };
  // A warning only when the alerts are known to be on. Otherwise the chart stays as it was.
  return <OpenResults key={patientUuid} data={data} failed={Boolean(error && data?.enabled) && !isPermissionDenied(error)} confirm={confirm} />;
};

/** On the results page. */
export const ConfirmedCriticalResults: React.FC<{ patientUuid: string }> = ({ patientUuid }) => (
  <ConfirmedResults data={useCriticalResults(patientUuid).data} />
);
