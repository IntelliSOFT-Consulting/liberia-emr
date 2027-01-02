import React, { useEffect, useState } from 'react';
import useSWR from 'swr';
import { TextArea } from '@carbon/react';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { Notes, NotRead, Warnings } from './allergy-check.component';
import { checkUrl, LONGEST_REASON, type MedicinesChecked } from './allergy-check';
import { useCurrentPatient } from './current-patient';
import styles from './allergy-check.scss';

/** An allergy can be recorded while the basket is open. */
const READ_EVERY_MS = 30_000;

const read = async (url: string) => (await openmrsFetch<MedicinesChecked>(url)).data;

/**
 * Above the buttons of the prescription form: whether the chosen medicine matches a recorded allergy, and the reason to go on.
 * The form cannot send the reason, so it goes to the server by itself when the user leaves the field, and waits there for the
 * prescription.
 */
const OrderFormCheck: React.FC<{ drug?: { uuid?: string } }> = ({ drug }) => {
  const patient = useCurrentPatient();
  const url = patient && drug?.uuid ? checkUrl(restBaseUrl, patient, 'drug', drug.uuid) : null;
  const { data, error } = useSWR(url, read, { refreshInterval: READ_EVERY_MS });
  const check = drug?.uuid ? data?.medicines[drug.uuid] : undefined;
  if (error) return <NotRead />;
  if (!patient || !drug?.uuid || !data || !check) return null;
  return (
    <div className={styles.inForm}>
      <Warnings warnings={check.warnings}>
        <Reason key={url} patient={patient} drug={drug.uuid} kept={check.reason} />
      </Warnings>
      <Notes state={data} known={check.known} warnings={check.warnings} />
    </div>
  );
};

const Reason: React.FC<{ patient: string; drug: string; kept: string | null }> = ({ patient, drug, kept }) => {
  const { t } = useTranslation();
  const { mutate } = useSWR<MedicinesChecked>(checkUrl(restBaseUrl, patient, 'drug', drug), read);
  const [reason, setReason] = useState(kept ?? '');
  const [state, setState] = useState<'' | 'saving' | 'kept' | 'failed'>(kept ? 'kept' : '');
  useEffect(() => {
    // Used with a prescription meanwhile, or older than an hour.
    if (!kept) setState((before) => (before === 'kept' ? '' : before));
  }, [kept]);

  const keep = async () => {
    const text = reason.trim();
    if (!text || text === kept) return;
    setState('saving');
    try {
      const { data } = await openmrsFetch<MedicinesChecked>(`${restBaseUrl}/liberiaemr/allergycheck/${encodeURIComponent(patient)}/reason`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: { drug, reason: text },
      });
      await mutate(data, { revalidate: false });
      setState('kept');
    } catch {
      setState('failed');
    }
  };

  return (
    <>
      <TextArea
        id="liberia-allergy-reason"
        labelText={t('allergyReason', 'Reason to prescribe it all the same')}
        helperText={t('allergyReasonHelp', 'It is kept with the prescription, with your name. Without it the prescription is not saved.')}
        rows={2}
        maxLength={LONGEST_REASON}
        value={reason}
        invalid={state === 'failed'}
        invalidText={t('allergyReasonNotKept', 'The reason was not sent. Change it or try again.')}
        onChange={(event: React.ChangeEvent<HTMLTextAreaElement>) => {
          setReason(event.target.value);
          setState('');
        }}
        onBlur={keep}
      />
      {/* Its height is fixed: leaving the field for the Save button must not move that button from under the pointer. */}
      <p className={styles.state} aria-live="polite" data-testid="allergy-reason-state">
        {state === 'saving' && t('allergyReasonSending', 'Sending the reason')}
        {state === 'kept' && t('allergyReasonKept', 'The reason goes with this prescription when you sign it.')}
      </p>
    </>
  );
};

export default OrderFormCheck;
