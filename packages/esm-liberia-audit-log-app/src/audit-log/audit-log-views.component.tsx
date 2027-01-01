import React, { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ContentSwitcher, Switch } from '@carbon/react';
import AuditLog from './audit-log.component';
import OpenedRecords from './opened-records.component';
import styles from './audit-log.scss';

/** The two logs for the ICT Unit: what was changed, and which records were opened. Only the one on show is loaded. */
const AuditLogViews: React.FC = () => {
  const { t } = useTranslation();
  const [view, setView] = useState<'changes' | 'opened'>('changes');
  return (
    <>
      <div className={styles.views}>
        <ContentSwitcher
          selectedIndex={view === 'changes' ? 0 : 1}
          onChange={({ name }: { name?: string | number }) => setView(name === 'opened' ? 'opened' : 'changes')}
        >
          <Switch name="changes" text={t('viewChanges', 'Changes')} />
          <Switch name="opened" text={t('openedRecords', 'Opened records')} />
        </ContentSwitcher>
      </div>
      {view === 'changes' ? <AuditLog /> : <OpenedRecords />}
    </>
  );
};

export default AuditLogViews;
