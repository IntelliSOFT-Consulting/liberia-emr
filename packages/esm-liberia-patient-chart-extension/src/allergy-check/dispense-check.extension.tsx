import React from 'react';
import useSWR from 'swr';
import { formatDatetime, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { Notes, NotRead, OnPrescription } from './allergy-check.component';
import { checkUrl, type PrescriptionsChecked } from './allergy-check';
import styles from './allergy-check.scss';

const read = async (url: string) => (await openmrsFetch<PrescriptionsChecked>(url)).data;
const when = (date: string) => formatDatetime(new Date(date), { noToday: true });

interface DispenseCheckProps {
  patientUuid?: string;
  medicationRequestBundle?: { request?: { id?: string } };
}

/** Beside the Dispense button: the allergies as they are now, and the reason of the prescriber. Dispensing is not stopped. */
const DispenseCheck: React.FC<DispenseCheckProps> = ({ patientUuid, medicationRequestBundle }) => {
  const order = medicationRequestBundle?.request?.id;
  const { data, error } = useSWR(patientUuid && order ? checkUrl(restBaseUrl, patientUuid, 'order', order) : null, read);
  if (error) return <NotRead />;
  const check = order ? data?.prescriptions[order] : undefined;
  if (!data || !check || check.hidden) return null;
  return (
    <div className={styles.dispensing}>
      <OnPrescription check={check} when={when} />
      <Notes state={data} known={Boolean(check.known)} warnings={check.warnings ?? []} />
    </div>
  );
};

export default DispenseCheck;
