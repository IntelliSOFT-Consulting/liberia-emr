import React from 'react';
import { useTranslation } from 'react-i18next';
import { formatDate, formatDatetime } from '@openmrs/esm-framework';
import { Button, Checkbox, InlineLoading, InlineNotification, Tag, TextArea } from '@carbon/react';
import type { ChartRow, ChartSource, Stay, Tag as RowTag } from './admission-chart.ts';
import type { ChartResult } from './load-admission-chart.ts';
import styles from './admission-chart.scss';

const moduleName = '@liberiaemr/esm-liberia-patient-chart-extension';

export type ChartState = ChartResult | { state: 'loading' };

/** Lines added by the last press of the button, or null when it has not been pressed since the list was read. */
export type LastAdd = number | null;

interface Props {
  id: string;
  label: string;
  rows: number;
  source: ChartSource;
  value: string;
  isView: boolean;
  isEdit: boolean;
  isDisabled: boolean;
  /** The user holds the privilege of the laboratory or pharmacy module, so an empty list means none. */
  readsModule: boolean;
  chart: ChartState;
  selected: string[];
  lastAdd: LastAdd;
  error?: string;
  onType: (text: string) => void;
  onToggle: (id: string) => void;
  onAdd: () => void;
  onReload: () => void;
}

const day = (date: Date) => formatDate(date, { time: false, noToday: true });

const AdmissionChartView: React.FC<Props> = (props) => {
  const { t } = useTranslation(moduleName, { useSuspense: false });
  const { id, label, value, chart } = props;

  if (props.isView) {
    return (
      <div className={styles.saved}>
        <p className={styles.label}>{label}</p>
        <p className={styles.text}>{value || t('blank', '(Blank)')}</p>
      </div>
    );
  }

  return (
    <div className={styles.container}>
      <p className={styles.label}>{label}</p>
      <ChartList {...props} />
      <TextArea
        id={id}
        labelText={t('dischargeSavedText', 'Saved in the summary. Check and edit it.')}
        value={value}
        rows={props.rows}
        disabled={props.isDisabled}
        invalid={Boolean(props.error)}
        invalidText={props.error}
        onChange={(event: React.ChangeEvent<HTMLTextAreaElement>) => props.onType(event.target.value)}
      />
      {chart.state === 'loading' ? null : (
        <Button kind="ghost" size="sm" type="button" onClick={props.onReload}>
          {t('dischargeReadAgain', 'Read the chart again')}
        </Button>
      )}
    </div>
  );
};

const Notice: React.FC<{ kind: 'info' | 'warning'; title: string }> = ({ kind, title }) => (
  <InlineNotification className={styles.notice} kind={kind} lowContrast hideCloseButton title={title} />
);

const ChartList: React.FC<Props> = (props) => {
  const { t } = useTranslation(moduleName, { useSuspense: false });
  const { chart, source, selected, lastAdd, readsModule } = props;
  const isResults = source === 'results';

  const notAvailable = isResults
    ? t(
        'dischargeResultsNotAvailable',
        'Laboratory results are not available to you. This does not mean that there are none. Ask someone who can read them.',
      )
    : t(
        'dischargeMedicinesNotAvailable',
        'Prescribed medicines are not available to you. This does not mean that there are none. Ask someone who can read them.',
      );

  switch (chart.state) {
    case 'loading':
      return <InlineLoading description={t('dischargeReading', 'Reading the chart...')} />;
    case 'refused':
      return <Notice kind="warning" title={notAvailable} />;
    case 'failed':
      return (
        <Notice
          kind="warning"
          title={
            isResults
              ? t(
                  'dischargeResultsFailed',
                  'The laboratory results could not be read, so none are shown. This does not mean that there are none. Check the chart. You can still write below and save.',
                )
              : t(
                  'dischargeMedicinesFailed',
                  'The medicines could not be read, so none are shown. This does not mean that there are none. Check the chart. You can still write below and save.',
                )
          }
        />
      );
    case 'noStay':
      return (
        <Notice
          kind="warning"
          title={t(
            'dischargeNoStay',
            'The admission date is not known, so nothing is listed. Check the chart. You can still write below and save.',
          )}
        />
      );
  }

  const { rows, later, past } = chart.list;
  if (!rows.length && !readsModule) return <Notice kind="warning" title={notAvailable} />;

  return (
    <>
      <StayNote stay={chart.stay} readAt={chart.readAt} />
      {props.isEdit ? (
        <p className={styles.note}>
          {t(
            'dischargeEditNote',
            'The text saved earlier has not been changed. Medicines and results may have changed since then.',
          )}
        </p>
      ) : null}
      {isResults ? null : (
        <p className={styles.note}>
          {source === 'homeMedicines'
            ? t(
                'dischargeHomeNote',
                'Prescriptions that are active or not yet started. Tick only what the patient must go on taking at home. Adding a line does not order the medicine.',
              )
            : t('dischargePrescribedNote', 'These medicines were prescribed. The list does not show which doses were given.')}
        </p>
      )}
      {isResults ? (
        <p className={styles.note}>
          {t(
            'dischargeResultsNote',
            'Tests ordered in the EMR. A test recorded only on a form is not listed. A result without a flag has not been judged normal.',
          )}
        </p>
      ) : null}
      {readsModule ? null : (
        <Notice
          kind="warning"
          title={t('dischargePartlyAvailable', 'You may not be able to see everything. The list can be incomplete.')}
        />
      )}
      {later ? (
        <Notice
          kind="info"
          title={t('dischargeLater', '{{count}} dated after {{date}} not listed. See the chart.', {
            count: later,
            date: day(chart.stay.end),
          })}
        />
      ) : null}
      {past ? (
        <Notice
          kind="info"
          title={t('dischargePast', '{{count}} stopped or ended medicines are not listed here.', { count: past })}
        />
      ) : null}
      {rows.length ? (
        <>
          <div className={styles.list}>
            {rows.map((row) => (
              <Row
                key={row.id}
                row={row}
                name={`${props.id}-${row.id}`}
                checked={selected.includes(row.id)}
                disabled={props.isDisabled}
                onToggle={() => props.onToggle(row.id)}
              />
            ))}
          </div>
          <Button
            kind="tertiary"
            size="sm"
            type="button"
            disabled={props.isDisabled || !selected.length}
            onClick={props.onAdd}
          >
            {t('dischargeAdd', 'Add the ticked lines to the text below')}
          </Button>
          {lastAdd === null ? null : (
            <p className={styles.note} role="status">
              {lastAdd
                ? t('dischargeAdded', '{{count}} added below. Check the text.', { count: lastAdd })
                : t('dischargeAlreadyThere', 'Already in the text below. Nothing was added.')}
            </p>
          )}
        </>
      ) : (
        <p className={styles.note}>
          {isResults
            ? t('dischargeNoResults', 'No laboratory tests found for this period.')
            : source === 'homeMedicines'
              ? t('dischargeNoHomeMedicines', 'No active prescriptions found.')
              : t('dischargeNoMedicines', 'No prescribed medicines found for this period.')}
        </p>
      )}
    </>
  );
};

const StayNote: React.FC<{ stay: Stay; readAt: Date }> = ({ stay, readAt }) => {
  const { t } = useTranslation(moduleName, { useSuspense: false });
  const period = { start: day(stay.start), end: day(stay.end), visitStart: day(stay.visitStart) };
  const read = t('dischargeReadAt', 'Read from the chart on {{when}}.', {
    when: formatDatetime(readAt, { noToday: true }),
  });
  if (stay.startSource === 'visit') {
    return (
      <Notice
        kind="warning"
        title={`${t(
          'dischargeAdmissionUnknown',
          'The admission date is not known. The list starts at the beginning of the visit, {{visitStart}}, and ends on {{end}}.',
          period,
        )} ${read}`}
      />
    );
  }
  return (
    <p className={styles.note}>
      {stay.startSource === 'ward'
        ? t('dischargePeriodWard', 'Admitted to the ward on {{start}}. Listed up to {{end}}.', period)
        : t(
            'dischargePeriodForm',
            'Admission date taken from the Inpatient Admission Form: {{start}}. Listed up to {{end}}.',
            period,
          )}{' '}
      {t(
        'dischargeOutside',
        'Items from earlier in the visit, which began on {{visitStart}}, or from after leaving the ward are marked.',
        period,
      )}{' '}
      {read}
    </p>
  );
};

const Row: React.FC<{ row: ChartRow; name: string; checked: boolean; disabled: boolean; onToggle: () => void }> = ({
  row,
  name,
  checked,
  disabled,
  onToggle,
}) => {
  const { t } = useTranslation(moduleName, { useSuspense: false });
  const tags: Record<RowTag, [string, 'red' | 'magenta' | 'gray' | 'blue']> = {
    stopped: [t('dischargeTagStopped', 'Stopped'), 'red'],
    ended: [t('dischargeTagEnded', 'Ended'), 'red'],
    flagged: [t('dischargeTagFlagged', 'Flagged'), 'magenta'],
    noResult: [t('dischargeTagNoResult', 'No result'), 'magenta'],
    preliminary: [t('dischargeTagPreliminary', 'Preliminary'), 'gray'],
    notStarted: [t('dischargeTagNotStarted', 'Not started'), 'blue'],
    beforeAdmission: [t('dischargeTagBefore', 'Earlier'), 'gray'],
    afterDischarge: [t('dischargeTagAfter', 'After leaving the ward'), 'gray'],
  };
  return (
    <div className={styles.row}>
      <Checkbox id={name} labelText={row.text} checked={checked} disabled={disabled} onChange={onToggle} />
      {row.tags.map((tag) => (
        <Tag key={tag} size="sm" type={tags[tag][1]}>
          {tags[tag][0]}
        </Tag>
      ))}
    </div>
  );
};

export default AdmissionChartView;
