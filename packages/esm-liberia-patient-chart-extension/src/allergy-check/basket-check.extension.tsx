import React from 'react';
import useSWR from 'swr';
import { getGlobalStore, openmrsFetch, restBaseUrl, useStore } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { actionOf, checkUrl, inBasket, type MedicinesChecked } from './allergy-check';
import { useCurrentPatient } from './current-patient';
import styles from './allergy-check.scss';

/** An allergy can be recorded while the basket is open. */
const READ_EVERY_MS = 30_000;

const read = async (url: string) => (await openmrsFetch<MedicinesChecked>(url)).data;

type Basket = { items?: Parameters<typeof actionOf>[0] };
const basketStore = getGlobalStore<Basket>('order-basket', { items: {} });

/**
 * On a medicine in the order basket. A renewed prescription and an order template reach the basket without the form, so the
 * user is sent there for the reason. Lab orders have this slot too: the server knows no medicine for them.
 */
const BasketCheck: React.FC<{ orderItemUuid?: string }> = ({ orderItemUuid }) => {
  const { t } = useTranslation();
  const patient = useCurrentPatient();
  const { items } = useStore(basketStore);
  const { data, error } = useSWR(patient && orderItemUuid ? checkUrl(restBaseUrl, patient, 'drug', orderItemUuid) : null, read, {
    refreshInterval: READ_EVERY_MS,
  });
  const action = patient && orderItemUuid ? actionOf(items, patient, orderItemUuid) : undefined;
  if (error && action && action !== 'DISCONTINUE') {
    return <p className={styles.tile}>{t('allergyCheckNotRead', 'This medicine could not be compared with the allergies. This does not mean that none matches.')}</p>;
  }
  const check = orderItemUuid ? data?.medicines[orderItemUuid] : undefined;
  const state = inBasket(check, action);
  if (state === 'nothing') return null;
  return (
    <p className={styles.tile} data-testid="allergy-basket">
      <strong>{t('allergyWarning', 'Allergy warning')}: </strong>
      {check?.warnings.map(({ allergy }) => allergy).join(', ')}.{' '}
      {state === 'reasonGiven'
        ? t('allergyReasonInBasket', 'Reason: {{reason}}', { reason: check?.reason })
        : t('allergyReasonMissing', 'Open this prescription and give a reason, or remove it. It is not saved without one.')}
    </p>
  );
};

export default BasketCheck;
