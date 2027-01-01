import React from 'react';
import { BrowserRouter } from 'react-router-dom';
import { DashboardExtension } from '@openmrs/esm-styleguide';
import { useSession, userHasAccess } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { opensImaging } from './imaging.ts';

/** "Imaging" in the chart's left nav. */
const ImagingLink: React.FC<{ basePath: string }> = ({ basePath }) => {
  const { t } = useTranslation();
  const user = useSession()?.user;
  if (!user || !opensImaging((privilege) => userHasAccess(privilege, user))) return null;
  return (
    <BrowserRouter>
      <DashboardExtension basePath={basePath} path="imaging" title={t('imaging', 'Imaging')} icon="omrs-icon-document" />
    </BrowserRouter>
  );
};

export default ImagingLink;
