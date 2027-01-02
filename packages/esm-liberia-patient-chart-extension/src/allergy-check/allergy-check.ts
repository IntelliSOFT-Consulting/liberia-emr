/**
 * What the server found when it compared a medicine with the recorded allergies (LE-721), without the screen. The server
 * compares, and refuses a prescription that matches until a reason is given (AllergyCheck.java). Nothing is compared here.
 */

export interface AllergyWarning {
  allergy: string;
  by: 'INGREDIENT' | 'GROUP';
  ingredient: string;
}

interface State {
  /** False when the check is switched off. */
  enabled: boolean;
  status: 'LISTED' | 'NONE' | 'NOT_RECORDED';
  /** Allergies that cannot be compared: typed ones, foods, other substances, and groups without a list. */
  notCompared: string[];
}

export interface MedicineCheck {
  /** False when the ingredients of the medicine are not in the formulary. */
  known: boolean;
  warnings: AllergyWarning[];
  /** The reason that this user gave, until the prescription is saved. */
  reason: string | null;
}

export interface MedicinesChecked extends State {
  medicines: Record<string, MedicineCheck>;
}

export interface PrescriptionCheck {
  hidden?: boolean;
  known?: boolean;
  warnings?: AllergyWarning[];
  /** The allergy was not among those that the prescriber saw. */
  isNew?: boolean;
  reason?: { text: string; allergies: string[]; by: string | null; when: string | null } | null;
}

export interface PrescriptionsChecked extends State {
  prescriptions: Record<string, PrescriptionCheck>;
}

export type Note = 'off' | 'notRecorded' | 'notCompared' | 'unknownMedicine' | 'compared';

/**
 * What has to be said beside the warnings. Only when every recorded allergy was compared does a page say that none
 * matches, and never when nothing is recorded.
 */
export function notes(state: State, known: boolean, warnings: AllergyWarning[]): Note[] {
  if (!state.enabled) return ['off'];
  if (state.status === 'NOT_RECORDED') return ['notRecorded'];
  if (state.status === 'NONE') return [];
  const found: Note[] = [];
  if (state.notCompared.length > 0) found.push('notCompared');
  if (!known) found.push('unknownMedicine');
  return found.length === 0 && warnings.length === 0 ? ['compared'] : found;
}

/** In the order basket: nothing, or whether the reason is still missing. */
export function inBasket(check: MedicineCheck | undefined, action: string | undefined): 'nothing' | 'reasonMissing' | 'reasonGiven' {
  if (!check || check.warnings.length === 0 || action === 'DISCONTINUE') return 'nothing';
  return check.reason ? 'reasonGiven' : 'reasonMissing';
}

interface BasketItem {
  action?: string;
  drug?: { uuid?: string };
}

/** What the basket does with this medicine, from the store of the orders app. */
export function actionOf(items: Record<string, Record<string, BasketItem[]>> | undefined, patient: string, drug: string): string | undefined {
  const all = Object.values(items?.[patient] ?? {}).flat();
  const same = all.filter((item) => item.drug?.uuid === drug).map(({ action }) => action);
  return same.find((action) => action !== 'DISCONTINUE') ?? same[0];
}

export const LONGEST_REASON = 255;

export const checkUrl = (base: string, patient: string, kind: 'drug' | 'order', uuid: string) =>
  `${base}/liberiaemr/allergycheck/${encodeURIComponent(patient)}?${kind}=${encodeURIComponent(uuid)}`;
