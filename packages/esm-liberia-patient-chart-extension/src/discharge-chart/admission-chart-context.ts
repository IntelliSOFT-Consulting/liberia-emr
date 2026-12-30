export interface ChartContext {
  patientUuid: string;
  visitUuid: string;
  mode: string;
}

type FieldNode = { value?: { meta?: Record<string, unknown> } };

const key = 'admissionChart';

/**
 * Form-engine expression helper for `readonly`. The engine gives a custom control its field but not the
 * patient, visit or mode, so they are left on the field for the control to read. Returns whether the
 * form is only being viewed, which is what `readonly` needs.
 */
export function admissionChartContext(
  node: FieldNode,
  patient: { id?: string } | null | undefined,
  visit: { uuid?: string } | null | undefined,
  mode: string,
): boolean {
  if (node?.value) {
    const context: ChartContext = { patientUuid: patient?.id ?? '', visitUuid: visit?.uuid ?? '', mode };
    node.value.meta = { ...node.value.meta, [key]: context };
  }
  return mode === 'view' || mode === 'embedded-view';
}

export function readChartContext(field: { meta?: unknown }): ChartContext | null {
  return ((field.meta as Record<string, unknown> | undefined)?.[key] as ChartContext | undefined) ?? null;
}
