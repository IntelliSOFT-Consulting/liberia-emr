import React, { useEffect, useState } from 'react';
import { Button, InlineNotification, Tag } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import { dosesOf, otherZone, sections, wasRemoved, type Chart, type Dose, type Medicine, type Saved, type Section } from './medication-chart.ts';
import DoseForm from './dose-form.component.tsx';
import { NotRead, OnPrescription } from '../allergy-check/allergy-check.component.tsx';
import { Allergies, AsOrdered, DoseLine, when } from './medication-lines.component.tsx';
import styles from './medication-chart.scss';

const ROWS = 50;

export type Trouble = 'failed' | 'refused' | null;

interface MedicationChartProps {
  chart: Chart;
  /** The last reading failed or was refused, so what is shown can be old. */
  trouble?: Trouble;
  serverNow: () => Date;
  save: (body: object, old?: Dose) => Promise<Saved>;
  readAgain: () => Promise<boolean>;
  initialOpen?: { medicine: Medicine; old?: Dose } | null;
}

const MedicationChart: React.FC<MedicationChartProps> = ({ chart, trouble = null, serverNow, save, readAgain, initialOpen = null }) => {
  const { t } = useTranslation();
  const [open, setOpen] = useState(initialOpen);
  const [showsAll, setShowsAll] = useState(false);
  const [isSavedUnread, setIsSavedUnread] = useState(false);
  useEffect(() => {
    if (!trouble) setIsSavedUnread(false);
  }, [trouble]);
  const titles: Record<Section, string> = {
    REGULAR: t('regularMedicines', 'Regular medicines'),
    AS_NEEDED: t('asNeededMedicines', 'As-needed medicines'),
    ONCE: t('onceOnlyMedicines', 'Once-only medicines'),
    IN_WORDS: t('medicinesInWords', 'Prescribed in words'),
    HIDDEN: t('hiddenMedicines', 'Hidden medicines'),
    OVER: t('medicinesOver', 'Stopped, ended or finished: no further dose'),
  };
  const states: Partial<Record<Medicine['state'], string>> = {
    STOPPED: t('medicineStopped', 'Stopped'),
    ENDED: t('medicineEnded', 'Ended'),
    FINISHED: t('medicineFinished', 'Given once, as prescribed'),
    NOT_STARTED: t('medicineNotStarted', 'Not started'),
  };
  const medicineOf = (dose: Dose) => chart.medicines.find(({ uuid }) => uuid === dose.order);
  const zone = otherZone(chart, serverNow());
  const history = [...chart.doses].reverse();

  const saved = isSavedUnread ? `${t('recordWasSaved', 'Your record was saved.')} ` : '';
  const refused = trouble === 'refused' && (
    <InlineNotification
      kind="error"
      lowContrast
      hideCloseButton
      title={saved + t('chartNotAllowed', 'You do not have access to the medication chart.')}
    />
  );
  // What is being entered is kept. Everything else goes.
  if (refused && !open) return refused;

  return (
    <div className={styles.chart}>
      <h2 className={styles.title}>{t('medicationChart', 'Medication chart')}</h2>
      <Allergies allergies={chart.allergies} />
      {chart.allergyCheck === null && <NotRead />}
      <p className={styles.quiet}>{t('chartReadAt', 'Read from the server at {{date}}', { date: when(chart.now) })}</p>
      {refused}
      {trouble === 'failed' && (
        <InlineNotification
          kind="warning"
          lowContrast
          hideCloseButton
          title={saved + t('chartIsOld', 'The chart could not be read again. What is shown is from {{date}}. Newer records can be missing.', { date: when(chart.now) })}
        />
      )}
      {zone && (
        <InlineNotification
          kind="warning"
          lowContrast
          hideCloseButton
          title={t('otherTimeZone', 'This computer is not in the time zone of the server ({{zone}}), so the times here differ from the ward clock. Correct the time zone of the computer before you record a dose.', { zone })}
        />
      )}
      {!chart.admitted && (
        <InlineNotification
          kind="info"
          lowContrast
          hideCloseButton
          title={
            chart.leftAt
              ? t('leftTheWard', 'The client left the ward on {{date}}. No dose can be recorded.', { date: when(chart.leftAt) })
              : t('notAdmitted', 'The client is not admitted on the Wards page. No dose can be recorded.')
          }
        />
      )}
      {open ? (
        <DoseForm
          key={`${open.medicine.uuid}-${open.old?.uuid}`}
          chart={chart}
          medicine={open.medicine}
          old={open.old}
          serverNow={serverNow}
          save={save}
          readAgain={readAgain}
          onClose={(isUnread) => {
            setIsSavedUnread(Boolean(isUnread));
            setOpen(null);
          }}
        />
      ) : (
        <>
          {chart.medicines.length === 0 && <p>{t('noMedicines', 'No medicine is prescribed.')}</p>}
          {sections(chart.medicines).map(({ section, medicines }) => (
            <section key={section} aria-label={titles[section]}>
              <h3 className={styles.heading}>{titles[section]}</h3>
              <ul className={styles.list}>
                {medicines.map((medicine) => {
                  const [last] = dosesOf(medicine, chart.doses);
                  return (
                    <li key={medicine.uuid} className={styles.medicine}>
                      <div>
                        <AsOrdered medicine={medicine} />
                        {medicine.canRecord && <OnPrescription check={chart.allergyCheck?.prescriptions[medicine.uuid]} when={when} />}
                        {states[medicine.state] && <Tag size="sm">{states[medicine.state]}</Tag>}
                        {last && <DoseLine dose={last} prefix={t('lastRecord', 'Last record of this medicine')} />}
                      </div>
                      {medicine.canRecord && (
                        <Button
                          kind="tertiary"
                          size="sm"
                          aria-label={`${t('recordDose', 'Record dose')}: ${medicine.medicine}`}
                          onClick={() => setOpen({ medicine })}
                        >
                          {t('recordDose', 'Record dose')}
                        </Button>
                      )}
                    </li>
                  );
                })}
              </ul>
            </section>
          ))}
          <h3 className={styles.heading}>{t('recordedDoses', 'Recorded doses')}</h3>
          {chart.admittedSince && (
            <p className={styles.quiet}>{t('dosesSince', 'Since the admission on {{date}}', { date: when(chart.admittedSince) })}</p>
          )}
          {history.length === 0 && <p>{t('noDoses', 'No dose is recorded.')}</p>}
          <ul className={styles.list}>
            {(showsAll ? history : history.slice(0, ROWS)).map((dose) => {
              const medicine = medicineOf(dose);
              return (
                <li key={dose.uuid} className={styles.medicine}>
                  <div>
                    {dose.medicine && <strong>{dose.medicine} </strong>}
                    <DoseLine dose={dose} />
                    {dose.recorded && (
                      <div className={styles.quiet}>{t('recordedOn', 'Recorded {{date}}', { date: when(dose.recorded) })}</div>
                    )}
                    {dose.corrected && (
                      <div>
                        <Tag size="sm">{wasRemoved(dose, chart.doses) ? t('removed', 'Removed') : t('corrected', 'Corrected')}</Tag>
                        {[dose.why, dose.correctedBy, dose.correctedAt && when(dose.correctedAt)].filter(Boolean).join(' · ')}
                      </div>
                    )}
                    {dose.replaces && <Tag size="sm">{t('isCorrection', 'Corrects an earlier record')}</Tag>}
                  </div>
                  {chart.mayRecord && !dose.corrected && !dose.hidden && medicine && !medicine.hidden && (
                    <Button
                      kind="ghost"
                      size="sm"
                      aria-label={`${t('correct', 'Correct')}: ${dose.medicine}, ${when(dose.time)}`}
                      onClick={() => setOpen({ medicine, old: dose })}
                    >
                      {t('correct', 'Correct')}
                    </Button>
                  )}
                </li>
              );
            })}
          </ul>
          {!showsAll && history.length > ROWS && (
            <Button kind="ghost" size="sm" onClick={() => setShowsAll(true)}>
              {t('showAllDoses', 'Show all {{count}} records', { count: history.length })}
            </Button>
          )}
        </>
      )}
    </div>
  );
};

export default MedicationChart;
