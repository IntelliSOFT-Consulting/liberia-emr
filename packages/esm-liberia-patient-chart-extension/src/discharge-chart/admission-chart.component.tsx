import React, { useCallback, useEffect, useRef, useState } from 'react';
import { formatDate, useSession, userHasAccess } from '@openmrs/esm-framework';
import { vitaminAEditingEncounterUuid } from '../forms/vitamin-a-session.ts';
import { readChartContext } from './admission-chart-context.ts';
import { addLines, type ChartSource, type StayIdentity } from './admission-chart.ts';
import { loadAdmissionChart } from './load-admission-chart.ts';
import AdmissionChartView, { type ChartState, type LastAdd } from './admission-chart-view.component.tsx';

/** What the form engine passes to a control, as far as it is used here. */
interface ControlProps {
  field: {
    id: string;
    label: string;
    isHidden?: boolean;
    isDisabled?: boolean;
    meta?: unknown;
    questionOptions: { rows?: number; chart: StayIdentity & { source: ChartSource; formUuid: string } };
  };
  value: string | null | undefined;
  errors?: Array<{ message?: string }>;
  setFieldValue: (value: string) => void;
}

const lineDate = (date: Date) => formatDate(date, { time: false, noToday: true });

/**
 * Form-engine control for a text answer that can be filled from the chart (LE-668). It shows the results
 * or medicines of the admission. The saved text changes only when the user types or adds ticked lines.
 */
const AdmissionChart: React.FC<ControlProps> = ({ field, value, errors, setFieldValue }) => {
  const session = useSession();
  const { chart: options, rows } = field.questionOptions;
  const context = readChartContext(field);
  const patientUuid = context?.patientUuid ?? '';
  const visitUuid = context?.visitUuid ?? '';
  const isEdit = context?.mode === 'edit';
  const isView = context?.mode === 'view' || context?.mode === 'embedded-view';
  const isShown = !field.isHidden && !isView;

  const [chart, setChart] = useState<ChartState>({ state: 'loading' });
  const [selected, setSelected] = useState<string[]>([]);
  const [lastAdd, setLastAdd] = useState<LastAdd>(null);
  // Only the newest request may fill the list.
  const request = useRef(0);

  const load = useCallback(() => {
    request.current += 1;
    const current = request.current;
    setChart({ state: 'loading' });
    setSelected([]);
    setLastAdd(null);
    const loading = patientUuid
      ? loadAdmissionChart(
          {
            ...options,
            patientUuid,
            visitUuid,
            isEdit,
            encounterUuid: isEdit ? vitaminAEditingEncounterUuid() : '',
          },
          lineDate,
        )
      : Promise.resolve<ChartState>({ state: 'noStay' });
    loading.then((result) => {
      if (request.current === current) setChart(result);
    });
    // The options are part of the form and do not change while it is open.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [patientUuid, visitUuid, isEdit]);

  useEffect(() => {
    if (isShown) load();
    return () => {
      request.current += 1;
    };
  }, [isShown, load]);

  if (field.isHidden) return null;

  const privilege = options.source === 'results' ? 'Manage Laboratory' : 'Manage Pharmacy';
  const add = () => {
    if (chart.state !== 'ready') return;
    const lines = chart.list.rows.filter((row) => selected.includes(row.id)).map((row) => row.text);
    const { text, added } = addLines(value, lines);
    if (added) setFieldValue(text);
    setSelected([]);
    setLastAdd(added);
  };

  return (
    <AdmissionChartView
      id={field.id}
      label={field.label}
      rows={rows ?? 4}
      source={options.source}
      value={value ?? ''}
      isView={isView}
      isEdit={isEdit}
      isDisabled={Boolean(field.isDisabled)}
      readsModule={Boolean(session?.user && userHasAccess(privilege, session.user))}
      chart={chart}
      selected={selected}
      lastAdd={lastAdd}
      error={errors?.[0]?.message}
      onType={setFieldValue}
      onToggle={(id) =>
        setSelected((ids) => (ids.includes(id) ? ids.filter((other) => other !== id) : [...ids, id]))
      }
      onAdd={add}
      onReload={load}
    />
  );
};

export default AdmissionChart;
