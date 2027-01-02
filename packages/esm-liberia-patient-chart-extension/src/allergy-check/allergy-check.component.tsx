import React from 'react';
import { InlineNotification } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import { notes, type AllergyWarning, type MedicinesChecked, type PrescriptionCheck, type PrescriptionsChecked } from './allergy-check.ts';
import styles from './allergy-check.scss';

/** The allergies that match, each with why. */
export const Warnings: React.FC<{ warnings: AllergyWarning[]; children?: React.ReactNode }> = ({ warnings, children }) => {
  const { t } = useTranslation();
  if (warnings.length === 0) return null;
  return (
    <div className={styles.warning} role="alert" data-testid="allergy-warning">
      <strong>{t('allergyWarning', 'Allergy warning')}</strong>
      <ul>
        {warnings.map(({ allergy, by, ingredient }) => (
          <li key={`${allergy}-${ingredient}`}>
            {by === 'GROUP'
              ? t('allergySameGroup', 'Recorded allergy: {{allergy}}. {{ingredient}} is in the same group.', { allergy, ingredient })
              : t('allergySameIngredient', 'Recorded allergy: {{allergy}}. This medicine contains {{ingredient}}.', { allergy, ingredient })}
          </li>
        ))}
      </ul>
      {children}
    </div>
  );
};

/** What was not compared. It never reads as "no allergy" when something was left out. */
export const Notes: React.FC<{ state: MedicinesChecked | PrescriptionsChecked; known: boolean; warnings: AllergyWarning[] }> = ({
  state,
  known,
  warnings,
}) => {
  const { t } = useTranslation();
  const words = {
    off: t('allergyCheckOff', 'The allergy check is switched off. Compare the medicine with the allergy list yourself.'),
    notRecorded: t('allergyNeverAsked', 'No allergy is recorded, and it is not recorded that there are none. Ask the client.'),
    notCompared: t('allergyNotCompared', 'These allergies cannot be compared with a medicine. Check them yourself: {{names}}.', {
      names: state.notCompared.join('; '),
    }),
    unknownMedicine: t('allergyUnknownMedicine', 'The ingredients of this medicine are not known here, so it cannot be compared. Check it yourself.'),
    compared: t('allergyCompared', 'The recorded medicine allergies do not match this medicine by ingredient or by listed group.'),
  };
  const found = notes(state, known, warnings);
  if (found.length === 0) return null;
  return (
    <div className={styles.notes} data-testid="allergy-notes">
      {found.map((note) => (
        <p key={note}>{words[note]}</p>
      ))}
    </div>
  );
};

/** On a prescription that is there already: the match as it is now, and the reason that was given. */
export const OnPrescription: React.FC<{ check?: PrescriptionCheck; when: (date: string) => string }> = ({ check, when }) => {
  const { t } = useTranslation();
  if (!check || check.hidden) return null;
  const warnings = check.warnings ?? [];
  const reason = check.reason;
  const given = reason && (
    <p>
      {t('allergyReasonGiven', 'Reason given when it was prescribed: {{reason}}', { reason: reason.text })}
      {` (${[reason.allergies.join(', '), reason.by, reason.when && when(reason.when)].filter(Boolean).join(' · ')})`}
    </p>
  );
  // The allergy was removed since. The reason stays with the prescription.
  if (warnings.length === 0) return given ? <div className={styles.notes}>{given}</div> : null;
  return (
    <Warnings warnings={warnings}>
      {check.isNew && (
        <p>
          <strong>
            {t('allergyIsNew', 'The prescriber has not given a reason for this allergy. It may have been recorded later. Ask before you go on.')}
          </strong>
        </p>
      )}
      {given}
    </Warnings>
  );
};

/** Failing to compare never looks like "no match". */
export const NotRead: React.FC = () => {
  const { t } = useTranslation();
  return (
    <InlineNotification
      kind="warning"
      lowContrast
      hideCloseButton
      title={t('allergyCheckNotRead', 'This medicine could not be compared with the allergies. This does not mean that none matches.')}
    />
  );
};
