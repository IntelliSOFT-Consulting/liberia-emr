import React, { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ContentSwitcher, IconSwitch, InlineNotification, Switch, Tab, Table, TableBody, TableCell, TableContainer, TableHead,
  TableHeader, TableRow, TabList, TabPanel, TabPanels, Tabs,
} from '@carbon/react';
import { ChartLine, Table as TableIcon } from '@carbon/react/icons';
import { formatDate, formatDatetime } from '@openmrs/esm-framework';
import { CardHeader } from '@openmrs/esm-patient-common-lib';
import {
  DAYS_PER_MONTH, INDICATORS, buildPlot, growthRows, type Child, type GrowthRow, type IndexedTables, type Indicator,
  type Measurement,
} from './growth';
import type { WhoMeasure } from '../forms/who-whz';
import GrowthPlot, { signed } from './growth-plot.component';
import styles from './growth-chart.scss';

interface GrowthChartProps {
  child: Child;
  measurements: Measurement[];
  tables: IndexedTables;
  /** False when no head circumference concept is configured. */
  withHeadCircumference: boolean;
  /** For tests: the view a user would pick. */
  initialView?: 'chart' | 'table';
  initialIndicator?: Indicator;
}

/** Growth of a child under 5 on the WHO Child Growth Standards. Shows, and leaves the reading to the provider. */
const GrowthChart: React.FC<GrowthChartProps> = ({
  child, measurements, tables, withHeadCircumference, initialView = 'chart', initialIndicator = 'weightForAge',
}) => {
  const { t } = useTranslation();
  const [view, setView] = useState(initialView);
  const indicators = INDICATORS.filter((item) => withHeadCircumference || item !== 'headCircumferenceForAge');
  const [tab, setTab] = useState(Math.max(0, indicators.indexOf(initialIndicator)));

  const names: Record<Indicator, string> = {
    weightForAge: t('weightForAge', 'Weight-for-age'),
    lengthHeightForAge: t('lengthHeightForAge', 'Length/height-for-age'),
    weightForLengthHeight: t('weightForLengthHeight', 'Weight-for-length/height'),
    headCircumferenceForAge: t('headCircumferenceForAge', 'Head circumference-for-age'),
  };

  return (
    <div className={styles.widget}>
      <CardHeader title={t('growthChart', 'Growth chart')}>
        <ContentSwitcher
          className={styles.views}
          size="sm"
          selectedIndex={view === 'chart' ? 0 : 1}
          onChange={({ name }: { name?: string | number }) => setView(name === 'table' ? 'table' : 'chart')}
        >
          <IconSwitch name="chart" text={t('chartView', 'Chart view')}><ChartLine size={16} /></IconSwitch>
          <IconSwitch name="table" text={t('tableView', 'Table view')}><TableIcon size={16} /></IconSwitch>
        </ContentSwitcher>
      </CardHeader>
      <div className={styles.body}>
        {!child.sex ? (
          <InlineNotification
            kind="info" lowContrast hideCloseButton
            title={t('growthSexNeeded', 'Sex is not recorded as male or female')}
            subtitle={t('growthSexNeededDetail', 'The WHO standards differ for boys and girls, so no lines or z-scores are shown. The measurements are listed.')}
          />
        ) : !child.birthDate ? (
          <InlineNotification
            kind="info" lowContrast hideCloseButton
            title={t('growthDateNeeded', 'The date of birth is an estimate')}
            subtitle={t('growthDateNeededDetail', 'Nothing is plotted by age. Weight-for-length/height is shown: under 87 cm is read as length and 87 cm or more as height, the WHO rule when the age is not known.')}
          />
        ) : null}
        <Tabs selectedIndex={tab} onChange={({ selectedIndex }: { selectedIndex: number }) => setTab(selectedIndex)}>
          <TabList aria-label={t('growthIndicators', 'Growth indicators')}>
            {indicators.map((item) => <Tab key={item}>{names[item]}</Tab>)}
          </TabList>
          <TabPanels>
            {indicators.map((item, index) => (
              <TabPanel key={item}>
                {index === tab ? (
                  <IndicatorPanel
                    indicator={item} name={names[item]} view={view} child={child} measurements={measurements} tables={tables}
                  />
                ) : null}
              </TabPanel>
            ))}
          </TabPanels>
        </Tabs>
        <div className={styles.notes}>
          <p>{t('growthSource', 'WHO Child Growth Standards (2006), by sex. The lines are z-scores −3, −2, 0 (median), +2 and +3.')}</p>
          <p>{t('growthPosition', 'Read as length under 24 months and as height from 24 months. The record does not say whether the child was lying or standing, so WHO’s 0.7 cm correction is not made.')}</p>
          <p>{t('growthPreterm', 'Age is counted from the date of birth and is not corrected for a child born early.')}</p>
          <p>{t('growthNoDiagnosis', 'The chart shows recorded measurements. It does not assess the child.')}</p>
        </div>
      </div>
    </div>
  );
};

interface IndicatorPanelProps {
  indicator: Indicator;
  name: string;
  view: 'chart' | 'table';
  child: Child;
  measurements: Measurement[];
  tables: IndexedTables;
}

const IndicatorPanel: React.FC<IndicatorPanelProps> = ({ indicator, name, view, child, measurements, tables }) => {
  const { t } = useTranslation();
  const rows = useMemo(() => growthRows(indicator, measurements, child, tables), [indicator, measurements, child, tables]);
  const plotted = rows.filter((row) => row.status === 'plotted');
  const [chosen, setChosen] = useState<WhoMeasure | null>(null);
  const measures = new Set(plotted.map((row) => row.measure));
  const measure = chosen ?? plotted[plotted.length - 1]?.measure ?? 'L';
  const plot = useMemo(() => buildPlot(indicator, rows, child, tables, measure), [indicator, rows, child, tables, measure]);
  const byHeight = indicator === 'weightForLengthHeight';
  const kg = indicator === 'weightForAge' || byHeight;

  const valueLabel = kg ? t('weightKg', 'Weight (kg)')
    : indicator === 'lengthHeightForAge' ? t('lengthHeightCm', 'Length/height (cm)')
      : t('headCircumferenceCm', 'Head circumference (cm)');
  const heightLabel = t('lengthHeightCm', 'Length/height (cm)');

  const age = (days: number | null) => {
    if (days === null) return '—';
    if (days < 0) return t('beforeBirth', 'Before birth');
    if (days < 61) return t('ageDays', '{{count}} days', { count: days });
    return t('ageMonths', '{{count}} months', { count: Math.floor(days / DAYS_PER_MONTH) });
  };
  const when = (row: GrowthRow) => (row.atBirth
    ? t('birthWeightRecorded', 'Birth weight, recorded {{date}}', { date: formatDate(new Date(row.recorded), { mode: 'standard', time: false }) })
    : formatDatetime(new Date(row.recorded), { mode: 'standard' }));
  const notes: Record<GrowthRow['status'], string> = {
    plotted: '',
    check: t('checkThisValue', 'Check this value'),
    noSex: t('noZNoSex', 'No z-score: sex not recorded'),
    noAge: t('noZNoAge', 'No z-score: date of birth is an estimate'),
    oedema: t('noZOedema', 'No z-score: bilateral pitting oedema recorded'),
    outsideTable: t('noZOutsideTable', 'No z-score: outside the WHO table'),
    after24Months: t('noZAfter24Months', 'Not plotted after 24 months'),
  };

  if (!rows.length) {
    return (
      <p className={styles.empty}>
        {byHeight
          ? t('noPairs', 'No weight and length/height recorded together.')
          : indicator === 'weightForAge' ? t('noWeights', 'No weight recorded.')
            : indicator === 'lengthHeightForAge' ? t('noHeights', 'No length or height recorded.')
              : t('noHeadCircumferences', 'No head circumference recorded.')}
      </p>
    );
  }

  const left = rows.filter((row) => row.status !== 'plotted').length;
  if (view === 'chart' && plot) {
    return (
      <>
        {byHeight && measures.size > 1 ? (
          <ContentSwitcher
            className={styles.measure}
            size="sm"
            selectedIndex={measure === 'L' ? 0 : 1}
            onChange={({ name: picked }: { name?: string | number }) => setChosen(picked === 'H' ? 'H' : 'L')}
          >
            <Switch name="L" text={t('underTwentyFourMonths', 'Length, under 24 months')} />
            <Switch name="H" text={t('fromTwentyFourMonths', 'Height, from 24 months')} />
          </ContentSwitcher>
        ) : null}
        <GrowthPlot
          plot={plot}
          title={name}
          xLabel={byHeight ? (measure === 'L' ? t('lengthCm', 'Length (cm)') : t('heightCm', 'Height (cm)')) : t('ageInMonths', 'Age (months)')}
          yLabel={valueLabel}
          describe={(index) => {
            const { row } = plot.points[index];
            return [
              `${row.value} ${kg ? 'kg' : 'cm'}${row.height === null ? '' : `, ${row.height} cm`}`,
              t('zScoreValue', 'z-score {{z}}', { z: signed(row.z as number, 2) }),
              when(row),
              age(row.ageDays),
            ];
          }}
        />
        {left ? (
          <p className={styles.left}>
            {t('notDrawn', 'Measurements not drawn: {{count}}. See the table view.', { count: left })}
          </p>
        ) : null}
      </>
    );
  }
  return (
    <>
      {view === 'chart' ? <p className={styles.left}>{t('nothingToPlot', 'Nothing can be plotted. The measurements are listed.')}</p> : null}
      <TableContainer className={styles.table}>
        <Table size="sm" useZebraStyles aria-label={name}>
          <TableHead>
            <TableRow>
              <TableHeader>{t('dateAndTime', 'Date and time')}</TableHeader>
              <TableHeader>{t('age', 'Age')}</TableHeader>
              <TableHeader>{valueLabel}</TableHeader>
              {byHeight ? <TableHeader>{heightLabel}</TableHeader> : null}
              <TableHeader>{t('zScore', 'Z-score')}</TableHeader>
              <TableHeader>{t('note', 'Note')}</TableHeader>
            </TableRow>
          </TableHead>
          <TableBody>
            {[...rows].reverse().map((row) => (
              <TableRow key={row.id}>
                <TableCell>{when(row)}</TableCell>
                <TableCell className={styles.nowrap}>{age(row.ageDays)}</TableCell>
                <TableCell>{row.value}</TableCell>
                {byHeight ? <TableCell>{row.height}</TableCell> : null}
                <TableCell>{row.z === null ? '—' : signed(row.z, 2)}</TableCell>
                <TableCell>{notes[row.status]}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </>
  );
};

export default GrowthChart;
