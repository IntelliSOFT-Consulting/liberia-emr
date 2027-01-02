import React from 'react';
import useSWR from 'swr';
import { DataTableSkeleton, InlineNotification } from '@carbon/react';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { failure, type Saved } from '../medication-chart/medication-chart.ts';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import { type ImagingPage } from './imaging.ts';
import Imaging from './imaging.component.tsx';

/** The Imaging page of the patient chart (LE-716). Somebody else can write a report meanwhile, so it is read again. */
const ImagingExtension: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const url = `${restBaseUrl}/liberiaemr/imaging/patient/${encodeURIComponent(patientUuid)}`;
  const { data, error, mutate } = useSWR<{ data: ImagingPage }>(patientUuid ? url : null, openmrsFetch, { refreshInterval: 60_000 });

  const save = async (path: string, body: object): Promise<Saved> => {
    try {
      await openmrsFetch(`${url}/${path}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body });
      await mutate();
      return { result: 'saved' };
    } catch (problem) {
      const failed = failure(problem);
      // What is on the server can be another thing than the page shows.
      await mutate();
      return failed;
    }
  };

  const isDenied = isPermissionDenied(error);
  return (
    <>
      {error && (
        <InlineNotification
          kind="error"
          lowContrast
          hideCloseButton
          title={
            isDenied
              ? t('imagingNotAllowed', 'You do not have access to imaging requests.')
              : t('imagingNotRead', 'Imaging could not be read. A request or a report can be missing here.')
          }
        />
      )}
      {data && !isDenied && <Imaging key={patientUuid} page={data.data} save={save} />}
      {!data && !error && <DataTableSkeleton rowCount={3} columnCount={3} />}
    </>
  );
};

export default ImagingExtension;
