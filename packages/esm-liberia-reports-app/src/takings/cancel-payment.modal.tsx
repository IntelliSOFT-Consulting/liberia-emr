import React, { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, InlineNotification, ModalBody, ModalFooter, ModalHeader, TextArea } from '@carbon/react';
import { showSnackbar } from '@openmrs/esm-framework';
import { cancelPayment, type Payment } from './takings.resource';

/** The length of the column that holds the reason. */
const MAX_REASON = 255;

interface CancelPaymentModalProps {
  payment: Payment;
  /** The amount as the page shows it, with the currency. */
  amount: string;
  closeModal: () => void;
  onCancelled: () => void;
}

/** Asks for the reason and cancels one payment (LE-693). The server checks the privilege and the reason again. */
const CancelPaymentModal: React.FC<CancelPaymentModalProps> = ({ payment, amount, closeModal, onCancelled }) => {
  const { t } = useTranslation();
  const [reason, setReason] = useState('');
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState('');

  const save = async () => {
    setIsSaving(true);
    setError('');
    try {
      await cancelPayment(payment, reason.trim());
    } catch (failure) {
      setError(failure?.responseBody?.error?.message ?? failure?.message ?? ' ');
      setIsSaving(false);
      return;
    }
    showSnackbar({ kind: 'success', title: t('paymentCancelled', 'Payment cancelled') });
    closeModal();
    onCancelled();
  };

  return (
    <>
      <ModalHeader closeModal={closeModal} title={t('cancelPayment', 'Cancel payment')} />
      <ModalBody>
        <p>
          {t('receiptNumber', 'Receipt number')}: {payment.receiptNumber ?? '-'}
          <br />
          {t('cashier', 'Cashier')}: {payment.cashier}
          <br />
          {payment.mode}: {amount}
        </p>
        <p>
          {t(
            'cancelPaymentExplainer',
            'The payment is taken off the total and stays listed under Voided payments, with your name and the reason. The bill waits for payment again. This cannot be undone.',
          )}
        </p>
        <TextArea
          id="cancel-payment-reason"
          labelText={t('cancelReason', 'Reason')}
          helperText={t('cancelReasonHelp', "Do not write the client's name.")}
          maxLength={MAX_REASON}
          rows={3}
          value={reason}
          onChange={(event: React.ChangeEvent<HTMLTextAreaElement>) => setReason(event.target.value)}
        />
        {error ? (
          <InlineNotification
            kind="error"
            lowContrast
            hideCloseButton
            title={t('paymentNotCancelled', 'The payment was not cancelled')}
            subtitle={error}
          />
        ) : null}
      </ModalBody>
      <ModalFooter>
        <Button kind="secondary" onClick={closeModal}>
          {t('keepPayment', 'Keep the payment')}
        </Button>
        <Button kind="danger" disabled={isSaving || !reason.trim()} onClick={save}>
          {t('cancelPayment', 'Cancel payment')}
        </Button>
      </ModalFooter>
    </>
  );
};

export default CancelPaymentModal;
