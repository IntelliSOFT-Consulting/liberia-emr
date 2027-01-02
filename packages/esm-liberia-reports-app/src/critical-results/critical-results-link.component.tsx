import React from 'react';
import { BrowserRouter, useLocation } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Tag } from '@carbon/react';
import { ConfigurableLink, useSession } from '@openmrs/esm-framework';
import { CRITICAL_RESULTS_DASHBOARD } from '../privileges';
import { useCriticalResults } from './critical-results.resource';

/** The link in the home menu, with the number that wait for this user. Not there while the alerts are switched off. */
function CriticalResultsLink() {
  const { t } = useTranslation();
  const session = useSession();
  const { pathname } = useLocation();
  const { answer } = useCriticalResults(Boolean(session?.user));
  if (!answer?.enabled) {
    return null;
  }
  const count = answer.results?.length ?? 0;
  const active = pathname.split('/').map(decodeURIComponent).includes(CRITICAL_RESULTS_DASHBOARD);
  return (
    <ConfigurableLink
      to={`\${openmrsSpaBase}/home/${CRITICAL_RESULTS_DASHBOARD}`}
      className={`cds--side-nav__link ${active ? 'active-left-nav-link' : ''}`}>
      {t('criticalResults', 'Critical results')} {count > 0 ? <Tag type="red" size="sm">{count}</Tag> : null}
    </ConfigurableLink>
  );
}

const CriticalResultsDashboardLink = () => (
  <BrowserRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
    <CriticalResultsLink />
  </BrowserRouter>
);

export default CriticalResultsDashboardLink;
