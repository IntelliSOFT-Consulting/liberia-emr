import React, { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, InlineLoading, InlineNotification, Select, SelectItem, TextInput } from '@carbon/react';
import { showModal, useSession } from '@openmrs/esm-framework';
import { exportUrl, type Payment, type Takings, type TakingsError, type Total, useTakings } from './takings.resource';
import { printPart } from './print';
import styles from './takings.scss';

const money = (amount: number) =>
  amount.toLocaleString('en', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

function ErrorNotice({ error }: { error: TakingsError }) {
  const { t } = useTranslation();
  const status = error.response?.status;
  if (status === 401 || status === 403) {
    return (
      <InlineNotification
        kind="warning"
        lowContrast
        hideCloseButton
        title={t('takingsNotPermitted', 'You do not have permission to see these takings')}
      />
    );
  }
  return (
    <InlineNotification
      kind="error"
      lowContrast
      hideCloseButton
      title={t('takingsLoadError', 'The takings could not be loaded')}
      subtitle={t('takingsLoadErrorBody', 'This does not mean that nothing was taken. Try again before you compare the cash.')}
    />
  );
}

interface Column {
  header: string;
  amount?: boolean;
  /** Left out of the print. */
  screenOnly?: boolean;
}

/** A plain table, so that the same one is read on the screen and on paper. */
function Figures({
  caption,
  columns,
  rows,
  total,
}: {
  caption: string;
  columns: Array<Column>;
  rows: Array<Array<React.ReactNode>>;
  /** The last two columns of the total line: the number and the amount. */
  total?: Total;
}) {
  const { t } = useTranslation();
  const align = (index: number) => ({
    ...(columns[index].amount ? { 'data-amount': true } : {}),
    ...(columns[index].screenOnly ? { 'data-screen-only': true } : {}),
  });
  return (
    <table>
      <caption>{caption}</caption>
      <thead>
        <tr>
          {columns.map(({ header }, index) => (
            <th key={header} scope="col" {...align(index)}>
              {header}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {rows.map((cells, row) => (
          <tr key={row}>
            {cells.map((cell, index) => (
              <td key={index} {...align(index)}>
                {cell}
              </td>
            ))}
          </tr>
        ))}
        {total ? (
          <tr>
            <th scope="row" colSpan={columns.length - 2}>
              {t('total', 'Total')}
            </th>
            <th data-amount>{total.count}</th>
            <th data-amount>{money(total.amount)}</th>
          </tr>
        ) : null}
      </tbody>
    </table>
  );
}

function Report({ takings, onCancelled }: { takings: Takings; onCancelled: () => void }) {
  const { t } = useTranslation();
  const { currency, payments, voided, refunds } = takings;
  const chosen = takings.cashiers.find(({ uuid }) => uuid === takings.cashier)?.name;
  const amount = { header: t('amountIn', 'Amount ({{currency}})', { currency }), amount: true };
  const number = { header: t('numberOfPayments', 'Payments'), amount: true };
  const receipt = { header: t('receiptNumber', 'Receipt number') };
  const time = { header: t('time', 'Time') };
  const cashPoint = { header: t('cashPoint', 'Cash point') };
  const cashier = { header: t('cashier', 'Cashier') };
  const mode = { header: t('paymentMode', 'Payment mode') };
  const action = { header: t('actions', 'Actions'), screenOnly: true };
  const cancel = (payment: Payment) => {
    const dispose = showModal('cancel-payment-modal', {
      payment,
      amount: `${currency} ${money(payment.amount)}`,
      closeModal: () => dispose(),
      onCancelled,
    });
  };
  // The day is in the heading. A row of another day, such as a payment voided later, shows its date too.
  const clock = (value: string | null | undefined) =>
    value?.startsWith(`${takings.date} `) ? value.slice(11) : (value ?? '-');

  return (
    <>
      <h1>{t('takingsOf', 'Takings of {{date}}', { date: takings.date })}</h1>
      <p>
        {t('facility', 'Facility')}: {takings.facility ?? '-'}
      </p>
      <p>
        {t('cashier', 'Cashier')}: {chosen ?? t('allCashiers', 'All cashiers')}
      </p>
      <p>{t('takingsReadAt', 'Read at {{time}}, server time', { time: takings.readAt })}</p>

      {payments.length === 0 ? (
        <p data-testid="no-payments">
          <strong>{t('noPayments', 'No payments were recorded on this day')}</strong>
        </p>
      ) : (
        <>
          <p data-testid="grand-total">
            <strong>
              {t('totalTaken', 'Total taken')}: {currency} {money(takings.total.amount)}
            </strong>
          </p>
          <h2>{t('byPaymentMode', 'By payment mode')}</h2>
          <Figures
            caption={t('byPaymentMode', 'By payment mode')}
            columns={[mode, number, amount]}
            rows={takings.byMode.map((row) => [row.mode, row.count, money(row.amount)])}
            total={takings.total}
          />
          {takings.byCashier.length > 1 ? (
            <>
              <h2>{t('byCashier', 'By cashier')}</h2>
              <Figures
                caption={t('byCashier', 'By cashier')}
                columns={[cashier, number, amount]}
                rows={takings.byCashier.map((row) => [row.cashier, row.count, money(row.amount)])}
                total={takings.total}
              />
            </>
          ) : null}
          <h2>{t('byCashPoint', 'By cash point, cashier and payment mode')}</h2>
          <Figures
            caption={t('byCashPoint', 'By cash point, cashier and payment mode')}
            columns={[cashPoint, cashier, mode, number, amount]}
            rows={takings.groups.map((row) => [row.cashPoint, row.cashier, row.mode, row.count, money(row.amount)])}
            total={takings.total}
          />
          <h2>{t('paymentList', 'List of payments')}</h2>
          <Figures
            caption={t('paymentList', 'List of payments')}
            columns={[
              receipt,
              time,
              cashier,
              mode,
              { header: t('reference', 'Reference') },
              amount,
              ...(takings.mayCancel ? [action] : []),
            ]}
            rows={payments.map((row) => [
              row.receiptNumber ?? '-',
              clock(row.time),
              row.cashier,
              row.mode,
              [row.reference, row.billAdjusted ? t('billAdjusted', 'Bill adjusted') : null].filter(Boolean).join('; ') || '-',
              money(row.amount),
              ...(takings.mayCancel
                ? [
                    <Button
                      key="cancel"
                      kind="danger--ghost"
                      size="sm"
                      aria-label={t('cancelPaymentOf', 'Cancel payment {{receipt}} of {{time}}', {
                        receipt: row.receiptNumber ?? '-',
                        time: clock(row.time),
                      })}
                      onClick={() => cancel(row)}>
                      {t('cancelPayment', 'Cancel payment')}
                    </Button>,
                  ]
                : []),
            ])}
          />
        </>
      )}

      {voided.length ? (
        <>
          <h2>{t('voidedPayments', 'Voided payments, not counted above')}</h2>
          <p>{t('voidedNote', 'Recorded or voided on this day. The cash may have been handed back.')}</p>
          <Figures
            caption={t('voidedPayments', 'Voided payments, not counted above')}
            columns={[
              receipt,
              time,
              { header: t('voidedAt', 'Voided') },
              { header: t('voidedBy', 'Voided by') },
              { header: t('cancelReason', 'Reason') },
              cashier,
              mode,
              amount,
            ]}
            rows={voided.map((row) => [
              row.receiptNumber ?? '-',
              clock(row.time),
              clock(row.voidedAt),
              row.voidedBy ?? '-',
              row.voidReason ?? '-',
              row.cashier,
              row.mode,
              money(row.amount),
            ])}
          />
        </>
      ) : null}

      {refunds.length ? (
        <>
          <h2>{t('refundsPaid', 'Refunds paid out, not taken off the total')}</h2>
          <p>
            {t('refundsNote', 'The system does not record how a refund was paid. Take off those paid in cash.')}{' '}
            {t('total', 'Total')}: {currency} {money(takings.refundedTotal.amount)}
          </p>
          <Figures
            caption={t('refundsPaid', 'Refunds paid out, not taken off the total')}
            columns={[receipt, time, { header: t('paidOutBy', 'Paid out by') }, amount]}
            rows={refunds.map((row) => [row.receiptNumber ?? '-', clock(row.time), row.cashier, money(row.amount)])}
          />
        </>
      ) : null}

      <div data-paper-only data-count hidden>
        <p>
          {t('cashCounted', 'Cash counted')} ({currency}): ____________________ {t('difference', 'Difference')}:
          ____________________
        </p>
        <p>
          {t('cashierSignature', 'Cashier, name and signature')}: ________________________________________
        </p>
        <p>
          {t('supervisorSignature', 'Supervisor, name and signature')}: ________________________________________
        </p>
      </div>
    </>
  );
}

/**
 * What was taken on one day, to compare with the cash counted (docs/metadata-specs/billing.md, "End of day").
 * Nothing is kept: neither the count nor that a day was closed.
 */
const EndOfDayTakings: React.FC = () => {
  const { t } = useTranslation();
  const userUuid = useSession()?.user?.uuid;
  const [date, setDate] = useState('');
  const [cashier, setCashier] = useState('');
  const report = useRef<HTMLElement>(null);
  const { answer, error, isLoading, isValidating, mutate } = useTakings(userUuid, date, cashier);
  // Kept while the next answer loads, so that the fields do not come and go. Never used for a figure.
  const lastKnown = useRef<Pick<Takings, 'date' | 'today' | 'scope' | 'cashiers'>>();
  const takings = !error && answer?.available ? answer : null;
  if (takings) {
    lastKnown.current = takings;
  }
  const known = lastKnown.current;

  if (!error && answer?.available === false) {
    return (
      <main className={styles.container}>
        <h1 className={styles.heading}>{t('endOfDayTakings', 'End of day takings')}</h1>
        <InlineNotification
          kind="info"
          lowContrast
          hideCloseButton
          title={t('takingsFacilityOnly', 'Each facility keeps its own takings')}
          subtitle={t('takingsFacilityOnlyBody', 'They are not sent to the national server.')}
        />
      </main>
    );
  }

  return (
    <main className={styles.container}>
      <h1 className={styles.heading}>{t('endOfDayTakings', 'End of day takings')}</h1>
      <p className={styles.explainer}>
        {known?.scope === 'all'
          ? t('takingsAllExplainer', 'The payments that each cashier recorded, to compare with the cash counted.')
          : t('takingsOwnExplainer', 'The payments that you recorded, to compare with the cash you counted.')}
      </p>
      <div className={styles.controls}>
        <TextInput
          id="takings-date"
          type="date"
          labelText={t('date', 'Date')}
          value={date || known?.today || ''}
          max={known?.today}
          onChange={(event: React.ChangeEvent<HTMLInputElement>) => setDate(event.target.value)}
        />
        {known?.scope === 'all' ? (
          <Select
            id="takings-cashier"
            labelText={t('cashier', 'Cashier')}
            value={cashier}
            onChange={(event: React.ChangeEvent<HTMLSelectElement>) => setCashier(event.target.value)}>
            <SelectItem value="" text={t('allCashiers', 'All cashiers')} />
            {known.cashiers.map(({ uuid, name }) => (
              <SelectItem key={uuid} value={uuid} text={name} />
            ))}
          </Select>
        ) : null}
        <Button kind="tertiary" size="md" disabled={isValidating} onClick={() => mutate()}>
          {t('refresh', 'Refresh')}
        </Button>
        {takings ? (
          <>
            <Button
              size="md"
              disabled={isValidating}
              onClick={() => printPart(report.current, t('takingsOf', 'Takings of {{date}}', { date: takings.date }))}>
              {t('print', 'Print')}
            </Button>
            {/* A plain link: the browser sends the session cookie and saves the file itself. */}
            <a className="cds--btn cds--btn--tertiary cds--btn--md" href={exportUrl(takings.date, cashier)} download>
              {t('downloadCsv', 'Download CSV')}
            </a>
          </>
        ) : null}
      </div>
      {error ? <ErrorNotice error={error} /> : null}
      {isLoading ? <InlineLoading description={t('takingsLoading', 'Loading the takings...')} /> : null}
      {takings ? (
        <section className={styles.report} ref={report} aria-label={t('endOfDayTakings', 'End of day takings')}>
          <Report takings={takings} onCancelled={() => mutate()} />
        </section>
      ) : null}
    </main>
  );
};

export default EndOfDayTakings;
