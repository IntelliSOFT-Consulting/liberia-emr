import React from 'react';
import { BrowserRouter } from 'react-router-dom';
import { DashboardExtension } from '@openmrs/esm-styleguide';
import { useSession, userHasAccess } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { opensChart } from './medication-chart.ts';

/** "Medication chart" in the chart's left nav, for whoever reads the medicines of the chart. */
const MedicationChartLink: React.FC<{ basePath: string }> = ({ basePath }) => {
  const { t } = useTranslation();
  const user = useSession()?.user;
  if (!user || !opensChart((privilege) => userHasAccess(privilege, user))) return null;
  return (
    <BrowserRouter>
      <DashboardExtension
        basePath={basePath}
        path="medication-chart"
        title={t('medicationChart', 'Medication chart')}
        icon="omrs-icon-medication"
      />
    </BrowserRouter>
  );
};

export default MedicationChartLink;
