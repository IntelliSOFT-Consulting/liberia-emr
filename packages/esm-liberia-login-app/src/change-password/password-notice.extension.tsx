import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { showModal, showSnackbar, useSession } from '@openmrs/esm-framework';
import { daysLeft, isNoticeDue, noteNotice } from './password-change-required';

/**
 * Tells a user once after signing in that the password ends soon. Mounted from `top-nav-info-slot`, so the message
 * comes on the first page after the sign-in and not on the login or location page.
 */
const PasswordNotice: React.FC = () => {
  const { t } = useTranslation();
  const session = useSession();
  const days = daysLeft(session);

  useEffect(() => {
    if (!isNoticeDue(session)) {
      return;
    }
    noteNotice(session);
    showSnackbar({
      kind: 'info',
      isLowContrast: true,
      timeoutInMs: 15000,
      title:
        days === 1
          ? t('passwordEndsTomorrow', 'Your password must be changed within a day')
          : t('passwordEndsSoon', 'Your password must be changed within {{days}} days', { days }),
      subtitle: t('passwordEndsSoonMessage', 'You can change it now, or later in the user menu.'),
      actionButtonLabel: t('changePassword', 'Change password'),
      onActionButtonClick: () => {
        const dispose = showModal('change-password-modal', { closeModal: () => dispose(), size: 'sm' });
      },
    });
  }, [days, session, t]);

  return null;
};

export default PasswordNotice;
