import React, { useState } from 'react';
import { Button, InlineNotification, RadioButton, RadioButtonGroup, Select, SelectItem, Tag, TextArea, TextInput } from '@carbon/react';
import { formatDatetime } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { type Named, type Saved } from '../medication-chart/medication-chart.ts';
import { hiddenText } from '../sensitive-values/sensitive-values.ts';
import { asks, needsWhy, resultBody, startResult, type ImagingPage, type ImagingRequest, type ResultEntry } from './imaging.ts';
import styles from './imaging.scss';

export const when = (date?: string | null) => (date ? formatDatetime(new Date(date), { noToday: true }) : null);
export const line = (...parts: Array<string | null | undefined>) => parts.filter(Boolean).join(' · ');

/** What was asked. The answer about pregnancy is shown as it was given, and nothing is concluded from it. */
export const Asked: React.FC<{ request: ImagingRequest }> = ({ request }) => {
  const { t } = useTranslation();
  return (
    <div>
      <strong>{request.hidden ? hiddenText : line(request.examination?.display, request.side?.display)}</strong>{' '}
      <Tag size="sm" type={request.urgency === 'EMERGENCY' ? 'red' : 'gray'}>
        {request.urgency === 'EMERGENCY' ? t('imagingEmergency', 'Emergency') : t('imagingRoutine', 'Routine')}
      </Tag>
      {request.question && <p className={styles.text}>{request.question}</p>}
      {request.xray && (
        <p>
          {t('pregnancyBeforeXray', 'Possible pregnancy')}:{' '}
          <strong>{request.pregnancy?.display ?? t('pregnancyNotAsked', 'Not asked')}</strong>
        </p>
      )}
      <p className={styles.quiet}>{t('requestedBy', 'Requested: {{who}}', { who: line(request.requestedBy, when(request.requestedAt)) })}</p>
    </div>
  );
};

interface FormProps {
  save: (path: string, body: object) => Promise<Saved>;
  onClose: () => void;
}

/** Saves, and closes only when the server said that it saved. What was entered stays otherwise. */
const Actions: React.FC<FormProps & { path: string; body: () => object; label: string }> = ({ save, onClose, path, body, label }) => {
  const { t } = useTranslation();
  const [error, setError] = useState<string | null>(null);
  const [isSaving, setIsSaving] = useState(false);
  const submit = async () => {
    setIsSaving(true);
    setError(null);
    const saved = await save(path, body());
    if (saved.result === 'saved') return onClose();
    setIsSaving(false);
    setError(
      saved.result === 'refused'
        ? saved.message || t('imagingNotSaved', 'This was not saved.')
        : t('imagingMayBeSaved', 'The server did not answer. This may have been saved. Close the form and look at the list before you save it again.'),
    );
  };
  return (
    <>
      {error && <InlineNotification kind="error" lowContrast hideCloseButton title={error} />}
      <div className={styles.row}>
        <Button kind="secondary" disabled={isSaving} onClick={onClose}>{t('close', 'Close')}</Button>
        <Button disabled={isSaving} onClick={submit}>{label}</Button>
      </div>
    </>
  );
};

const Choice: React.FC<{ id: string; label: string; hint?: string; options: Named[]; value: string; onChange: (value: string) => void }> = ({
  id, label, hint, options, value, onChange,
}) => (
  <Select id={`imaging-${id}`} labelText={label} helperText={hint} value={value} onChange={(event) => onChange(event.target.value)}>
    <SelectItem value="" text="" />
    {options.map(({ uuid, display }) => <SelectItem key={uuid} value={uuid} text={display} />)}
  </Select>
);

export const RequestForm: React.FC<FormProps & { page: ImagingPage; initial?: string }> = ({ page, initial = '', ...common }) => {
  const { t } = useTranslation();
  const [entry, setEntry] = useState({ examination: initial, side: '', question: '', urgency: '', pregnancy: '' });
  const change = (part: Partial<typeof entry>) => setEntry((before) => ({ ...before, ...part }));
  const asked = asks(page, entry.examination);
  return (
    <section aria-label={t('requestImaging', 'Request imaging')} className={styles.page}>
      <h3 className={styles.title}>{t('requestImaging', 'Request imaging')}</h3>
      <Choice id="examination" label={t('examination', 'Examination')} options={page.examinations} value={entry.examination}
        // What was answered belonged to the other examination.
        onChange={(examination) => change({ examination, side: '', pregnancy: '' })} />
      {asked.side && <Choice id="side" label={t('imagingSide', 'Side')} options={page.side} value={entry.side} onChange={(side) => change({ side })} />}
      <TextArea id="imaging-question" labelText={t('clinicalQuestion', 'Clinical question')} value={entry.question} maxLength={5000}
        onChange={(event) => change({ question: event.target.value })} />
      <Choice id="urgency" label={t('imagingUrgency', 'Urgency')} options={page.urgency} value={entry.urgency} onChange={(urgency) => change({ urgency })} />
      {asked.pregnancy && (
        <Choice id="pregnancy" label={t('askPregnancy', 'Could the client be pregnant?')} options={page.pregnancy} value={entry.pregnancy}
          hint={t('askPregnancyHint', 'The answer is shown to the person who does the X-ray. It does not stop the request.')}
          onChange={(pregnancy) => change({ pregnancy })} />
      )}
      <Actions {...common} path="request" label={t('sendRequest', 'Send request')}
        body={() => ({ ...entry, side: asked.side ? entry.side : '', pregnancy: asked.pregnancy ? entry.pregnancy : '' })} />
    </section>
  );
};

/** Done, not done, the report, a correction, or the reason to cancel. */
export const ResultForm: React.FC<FormProps & { request: ImagingRequest; cancels: boolean; now: Date }> = ({ request, cancels, now, ...common }) => {
  const { t } = useTranslation();
  const old = request.result;
  const [entry, setEntry] = useState<ResultEntry>(() => ({ ...startResult(now, old), ...(cancels ? { outcome: 'CANCELLED' as const } : {}) }));
  const field = (key: keyof ResultEntry) => ({
    id: `imaging-${key}`,
    value: entry[key],
    onChange: (event: { target: { value: string } }) => setEntry((before) => ({ ...before, [key]: event.target.value })),
  });
  return (
    <section aria-label={t('imagingResult', 'Result of the request')} className={styles.page}>
      <Asked request={request} />
      {!cancels && (
        <RadioButtonGroup name="imaging-outcome" legendText={t('wasItDone', 'Was the examination done?')} valueSelected={entry.outcome}
          onChange={(value) => setEntry((before) => ({ ...before, outcome: value as ResultEntry['outcome'] }))}>
          <RadioButton id="imaging-done" value="DONE" labelText={t('examinationDone', 'Done')} />
          <RadioButton id="imaging-not-done" value="NOT_DONE" labelText={t('imagingNotDone', 'Not done')} />
        </RadioButtonGroup>
      )}
      {entry.outcome === 'DONE' && (
        <>
          <TextInput type="datetime-local" labelText={t('examinationWhen', 'Date and time of the examination')} {...field('time')} />
          <TextInput labelText={t('filmPlace', 'Where the film is kept')} maxLength={250} {...field('filmPlace')} />
          <h4>{t('imagingReport', 'Report')}</h4>
          <p className={styles.quiet}>{t('reportLater', 'Leave it empty when the report is written later. The request stays on the work list until then.')}</p>
          <TextArea labelText={t('imagingFindings', 'Findings')} maxLength={5000} {...field('findings')} />
          <TextArea labelText={t('imagingConclusion', 'Conclusion')} maxLength={5000} {...field('conclusion')} />
          <TextArea labelText={t('limitsOptional', 'Limits of the examination (optional)')} maxLength={5000} {...field('limits')} />
          <TextInput labelText={t('whoReported', 'Name of the person who read the images')} maxLength={250} {...field('reporter')} />
          <TextInput type="datetime-local" labelText={t('reportWhen', 'Date and time of the report')} {...field('reportedAt')} />
        </>
      )}
      {(entry.outcome === 'NOT_DONE' || cancels) && (
        <TextInput labelText={cancels ? t('whyCancelled', 'Why is the request cancelled?') : t('whyNotDone', 'Why was it not done?')} maxLength={250} {...field('reason')} />
      )}
      {needsWhy(entry, old) && (
        <TextInput labelText={t('whyChanged', 'Why is the record changed?')} helperText={t('firstVersionStays', 'The earlier version stays on the page.')} maxLength={250} {...field('why')} />
      )}
      <Actions {...common} path={`request/${encodeURIComponent(request.uuid)}/result`} body={() => resultBody(entry, old)}
        label={cancels ? t('cancelRequest', 'Cancel request') : t('saveImagingResult', 'Save')} />
    </section>
  );
};
