import React, { useState } from 'react';
import { Button, Checkbox, InlineNotification, RadioButton, RadioButtonGroup, Select, SelectItem, TextInput } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import {
  differs,
  dosesOf,
  localMinute,
  problems,
  request,
  startEntry,
  type Chart,
  type Dose,
  type Entry,
  type Medicine,
  type Problem,
  type Saved,
} from './medication-chart.ts';
import { AsOrdered, DoseLine } from './medication-lines.component.tsx';
import styles from './medication-chart.scss';

interface DoseFormProps {
  chart: Chart;
  medicine: Medicine;
  /** The record to correct. */
  old?: Dose;
  serverNow: () => Date;
  save: (body: object, old?: Dose) => Promise<Saved>;
  onClose: () => void;
  initialEarlier?: Dose[];
}

/** Records one dose, or corrects one. The allergies stay above it on the page. */
const DoseForm: React.FC<DoseFormProps> = ({ chart, medicine, old, serverNow, save, onClose, initialEarlier = [] }) => {
  const { t } = useTranslation();
  const [entry, setEntry] = useState<Entry>(() => startEntry(medicine, serverNow(), old));
  const [shownProblems, setShownProblems] = useState<Problem[]>([]);
  const [earlier, setEarlier] = useState<Dose[]>(initialEarlier);
  const [isConfirmed, setIsConfirmed] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [isSaving, setIsSaving] = useState(false);
  // What the nurse saw here. A dose that another computer saves meanwhile is not in it, and the server asks about it.
  const [seen] = useState(() => dosesOf(medicine, chart.doses));

  const change = (part: Partial<Entry>) => {
    setEntry((before) => ({ ...before, ...part }));
    setShownProblems([]);
    // What was confirmed was this entry and no other.
    setEarlier([]);
    setIsConfirmed(false);
  };
  const invalid = (problem: Problem) => shownProblems.includes(problem);

  const submit = async () => {
    const found = problems(entry, medicine, chart, serverNow(), Boolean(old));
    setShownProblems(found);
    setError(null);
    if (found.length || (earlier.length && !isConfirmed)) return;
    setIsSaving(true);
    const confirmed = isConfirmed ? earlier.map(({ uuid }) => uuid) : [];
    const saved = await save(request(entry, medicine, seen.map(({ uuid }) => uuid), confirmed, chart, old), old);
    setIsSaving(false);
    if (saved.result === 'saved') {
      onClose();
    } else if (saved.result === 'earlier') {
      setEarlier(saved.earlier);
      setIsConfirmed(false);
    } else if (saved.result === 'refused') {
      setError(saved.message || t('doseNotSaved', 'The record was not saved.'));
    } else {
      setError(
        t('doseMayBeSaved', 'The server did not answer. The record may have been saved. Close this, and look at the chart before you record it again.'),
      );
    }
  };

  return (
    <section className={styles.form} aria-label={t('recordDose', 'Record dose')}>
      <h3 className={styles.heading}>{old ? t('correctRecord', 'Correct a record') : t('recordDose', 'Record dose')}</h3>
      <AsOrdered medicine={medicine} />
      {old ? (
        <DoseLine dose={old} prefix={t('recordedAs', 'Recorded as')} />
      ) : seen.length ? (
        <DoseLine dose={seen[0]} prefix={t('lastRecord', 'Last record of this medicine')} />
      ) : (
        <p className={styles.quiet}>{t('noRecordYet', 'No dose of this medicine is recorded in this stay.')}</p>
      )}

      {old && (
        <TextInput
          id="dose-why"
          labelText={t('whyCorrected', 'Why is the record corrected?')}
          value={entry.why}
          maxLength={250}
          invalid={invalid('why')}
          invalidText={t('whyRequired', 'Enter the reason. The first record stays in the history.')}
          onChange={(event) => change({ why: event.target.value })}
        />
      )}
      <RadioButtonGroup
        name="dose-outcome"
        legendText={t('doseOutcome', 'Was the dose given?')}
        valueSelected={entry.outcome}
        invalid={invalid('outcome')}
        invalidText={t('chooseOne', 'Choose one')}
        onChange={(value) => change({ outcome: value as Entry['outcome'] })}
      >
        <RadioButton id="dose-given" value="given" labelText={t('doseGiven', 'Given')} />
        <RadioButton id="dose-not-given" value="notGiven" labelText={t('doseNotGiven', 'Not given')} />
        {old && <RadioButton id="dose-remove" value="remove" labelText={t('removeRecord', 'Remove: recorded by mistake')} />}
      </RadioButtonGroup>

      {entry.outcome !== 'remove' && (
        <TextInput
          id="dose-time"
          type="datetime-local"
          labelText={t('doseTime', 'Date and time')}
          value={entry.time}
          max={localMinute(serverNow())}
          invalid={invalid('time') || invalid('future')}
          invalidText={
            invalid('future') ? t('timeInFuture', 'The time cannot be later than now') : t('timeRequired', 'Enter the date and time')
          }
          onChange={(event) => change({ time: event.target.value })}
        />
      )}
      {entry.outcome === 'given' && (
        <>
          {medicine.doseUnit ? (
            <TextInput
              id="dose-amount"
              inputMode="decimal"
              labelText={t('amountGiven', 'Amount given ({{unit}})', { unit: medicine.doseUnit.display })}
              value={entry.amount}
              invalid={invalid('amount')}
              invalidText={t('amountRequired', 'Enter a number above 0, such as 2.5')}
              // Typing replaces the prescribed amount. Digits added to it would be another dose.
              onFocus={(event) => event.target.select()}
              onChange={(event) => change({ amount: event.target.value })}
            />
          ) : (
            <TextInput
              id="dose-amount"
              labelText={t('amountInWords', 'Amount given, with its unit')}
              value={entry.amountText}
              maxLength={250}
              invalid={invalid('amount')}
              invalidText={t('amountWordsRequired', 'Enter the amount given')}
              onChange={(event) => change({ amountText: event.target.value })}
            />
          )}
          <Select
            id="dose-route"
            labelText={t('doseRoute', 'Route')}
            value={entry.route}
            invalid={invalid('route')}
            invalidText={t('chooseOne', 'Choose one')}
            onChange={(event) => change({ route: event.target.value })}
          >
            <SelectItem value="" text="" />
            {[...(medicine.route ? [medicine.route] : []), ...chart.routes.filter(({ uuid }) => uuid !== medicine.route?.uuid)].map(
              ({ uuid, display }) => <SelectItem key={uuid} value={uuid} text={display} />,
            )}
          </Select>
          {differs(entry, medicine) && (
            <p role="status">{t('differsFromPrescription', 'This is not the amount or route that was prescribed. Record what was given.')}</p>
          )}
        </>
      )}
      {entry.outcome === 'notGiven' && (
        <>
          <Select
            id="dose-reason"
            labelText={t('whyNotGiven', 'Why was it not given?')}
            value={entry.reason}
            invalid={invalid('reason')}
            invalidText={t('chooseOne', 'Choose one')}
            onChange={(event) => change({ reason: event.target.value })}
          >
            <SelectItem value="" text="" />
            {chart.reasons.map(({ uuid, display }) => (
              <SelectItem key={uuid} value={uuid} text={display} />
            ))}
          </Select>
          {entry.reason === chart.otherReason && (
            <TextInput
              id="dose-reason-text"
              labelText={t('otherReason', 'Other reason')}
              value={entry.reasonText}
              maxLength={250}
              invalid={invalid('reasonText')}
              invalidText={t('otherReasonRequired', 'Enter the reason')}
              onChange={(event) => change({ reasonText: event.target.value })}
            />
          )}
        </>
      )}

      {earlier.length > 0 && (
        <div role="alert" className={styles.earlier}>
          <strong>{t('recordedAlready', 'This medicine was recorded already:')}</strong>
          <ul>
            {earlier.map((dose) => (
              <li key={dose.uuid}>
                <DoseLine dose={dose} />
              </li>
            ))}
          </ul>
          <Checkbox
            id="dose-confirm"
            checked={isConfirmed}
            labelText={t('confirmAnother', 'I have looked at this. Mine is another dose, and it is to be recorded as well.')}
            onChange={(_event, { checked }) => setIsConfirmed(checked)}
          />
        </div>
      )}
      {error && <InlineNotification kind="error" lowContrast hideCloseButton title={error} />}
      <div className={styles.buttons}>
        <Button kind="secondary" disabled={isSaving} onClick={onClose}>
          {t('cancel', 'Cancel')}
        </Button>
        <Button disabled={isSaving || (earlier.length > 0 && !isConfirmed)} onClick={submit}>
          {isSaving ? t('savingRecord', 'Saving…') : t('saveRecord', 'Save record')}
        </Button>
      </div>
    </section>
  );
};

export default DoseForm;
