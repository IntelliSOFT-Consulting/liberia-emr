import React, { useEffect, useRef, useState } from 'react';
import { InlineNotification } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { holdsHiddenValue } from './sensitive-values';
import { useSensitiveStatus } from './use-sensitive-status';
import './sensitive-values.scss';

const answers = 'custom:(uuid,encounterType:(uuid,display),obs:(uuid,concept:(uuid),value,groupMembers:(uuid,concept:(uuid),value)))';

interface FormGateProps {
  patientUuid: string;
  encounterUuid?: string;
}

/**
 * Covers a saved form that holds hidden answers. The form engine would show them as blank, and would clear or
 * repeat them when the form is saved. The server refuses such a save as well.
 */
const SensitiveFormGate: React.FC<FormGateProps> = ({ patientUuid, encounterUuid }) =>
  patientUuid && encounterUuid ? <Gate patientUuid={patientUuid} encounterUuid={encounterUuid} /> : null;

const Gate: React.FC<{ patientUuid: string; encounterUuid: string }> = ({ patientUuid, encounterUuid }) => {
  const { t } = useTranslation();
  const status = useSensitiveStatus(patientUuid);
  const enabled = Boolean(status?.enabled);
  const [isHidden, setIsHidden] = useState(false);
  const cover = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    openmrsFetch(`${restBaseUrl}/encounter/${encounterUuid}?v=${answers}`, { signal: controller.signal })
      .then(({ data }) => setIsHidden(holdsHiddenValue(data)))
      // Not known, so the form stays covered.
      .catch(() => !controller.signal.aborted && setIsHidden(true));
    return () => controller.abort();
  }, [enabled, encounterUuid]);

  // The form is a sibling in the same slot. Covered, it must not take the keyboard either.
  useEffect(() => {
    const own = cover.current?.closest('[data-extension-id]') ?? cover.current;
    const siblings = isHidden && own?.parentElement ? Array.from(own.parentElement.children).filter((one) => one !== own) : [];
    siblings.forEach((one) => one.setAttribute('inert', ''));
    return () => siblings.forEach((one) => one.removeAttribute('inert'));
  });

  if (!isHidden) return null;
  return (
    <div ref={cover} className="liberia-sensitive-form-gate">
      <InlineNotification
        kind="info"
        lowContrast
        hideCloseButton
        title={t('formHasHidden', 'This form holds hidden sensitive answers')}
        subtitle={
          status?.permitted
            ? t('formShowFirst', 'Close it, choose "Show sensitive values" in the patient banner, and open it again.')
            : t('formNotPermitted', 'You need permission to see them before you can open or change this form.')
        }
      />
    </div>
  );
};

export default SensitiveFormGate;
