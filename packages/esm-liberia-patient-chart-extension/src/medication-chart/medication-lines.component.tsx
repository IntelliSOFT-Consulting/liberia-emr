import React from 'react';
import { formatDatetime } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { hiddenText } from '../sensitive-values/sensitive-values.ts';
import type { AllergyList, Dose, Medicine } from './medication-chart.ts';
import styles from './medication-chart.scss';

export const when = (date: string) => formatDatetime(new Date(date), { noToday: true });

/** A list that was not read never looks like "none". */
export const Allergies: React.FC<{ allergies?: AllergyList }> = ({ allergies }) => {
  const { t } = useTranslation();
  const isListed = allergies?.status === 'LISTED' && Boolean(allergies.names?.length);
  return (
    <p className={styles.allergies} role="note">
      <strong>{t('allergies', 'Allergies')}: </strong>
      {isListed
        ? allergies?.names?.join('; ')
        : allergies?.status === 'NONE'
          ? t('noKnownAllergies', 'No known allergies')
          : allergies?.status === 'NOT_RECORDED'
            ? t('allergiesNotRecorded', 'Nothing is recorded. It is not known whether the client has allergies.')
            : t('allergiesNotRead', 'The list could not be read. This does not mean that there are none.')}
    </p>
  );
};

/** The prescription in the words and numbers of the prescriber. */
export const AsOrdered: React.FC<{ medicine: Medicine }> = ({ medicine }) => {
  const { t } = useTranslation();
  if (medicine.hidden) return <strong>{hiddenText}</strong>;
  const dose = [medicine.dose, medicine.doseUnit?.display].filter((part) => part != null).join(' ');
  return (
    <div>
      <strong>{medicine.medicine}</strong>
      <div>{[dose, medicine.route?.display, medicine.frequency].filter(Boolean).join(' · ')}</div>
      {medicine.kind === 'AS_NEEDED' && (
        <div>
          {medicine.asNeededFor
            ? t('asNeededFor', 'As needed for: {{reason}}', { reason: medicine.asNeededFor })
            : t('asNeeded', 'As needed')}
        </div>
      )}
      {medicine.instructions && <div>{medicine.instructions}</div>}
      <div className={styles.quiet}>
        {medicine.state === 'NOT_STARTED' ? t('startsOn', 'Starts') : t('startedOn', 'Started')} {medicine.start && when(medicine.start)}
        {medicine.end && ` · ${t('endsOn', 'End')} ${when(medicine.end)}`}
        {medicine.beforeAdmission && ` · ${t('beforeAdmission', 'Prescribed before this admission')}`}
      </div>
    </div>
  );
};

/** One record in one line. */
export const DoseLine: React.FC<{ dose: Dose; prefix?: string }> = ({ dose, prefix }) => {
  const { t } = useTranslation();
  const amount = dose.amountText || [dose.amount, dose.unit?.display].filter((part) => part != null).join(' ');
  const result = dose.hidden
    ? hiddenText
    : dose.given
      ? [t('doseGiven', 'Given'), amount, dose.route?.display]
      : [t('doseNotGiven', 'Not given'), dose.reason?.display, dose.reasonText];
  return (
    <span>
      {prefix && `${prefix}: `}
      {when(dose.time)} · {Array.isArray(result) ? result.filter(Boolean).join(' · ') : result}
      {dose.by && ` · ${dose.by}`}
    </span>
  );
};
