import { useMemo } from 'react';
import type { EPartographConfig } from '../../config-schema';
import { findObs, getNumericObsValue, type PartographEncounter } from '../use-partograph-encounters';

/**
 * The four CDS states that the WHO partograph defines.
 * These map directly to the toast variants shown in the designs.
 *
 *  - normal:   Labour is progressing as expected (≤ Alert Line). → Green toast.
 *  - alert:    Labour has crossed the Alert Line but not yet the Action Line. → Yellow toast.
 *  - action:   Labour has crossed the Action Line. Immediate clinical decision required. → Red toast.
 *  - due:      The next partograph assessment is overdue. → Blue/info toast.
 *  - delivered: Delivery has occurred (Stage 3 recorded). Intrapartum alerts suppressed. → Success notification.
 *  - none:     No data yet — no toast.
 */
export type PartographAlertStatus = 'normal' | 'alert' | 'action' | 'due' | 'delivered' | 'none';

export interface PartographAlertResult {
  status: PartographAlertStatus;
  /** ISO timestamp of T₀ (when dilation first reached alertLine.startDilationCm). */
  t0?: Date;
  /** The most recent cervical dilation reading (cm). Later entries may not have one. */
  currentDilationCm?: number;
  /** When that reading was taken. */
  dilationReadAt?: Date;
  /** Dilation on the Alert Line when that reading was taken (cm). */
  alertLineDilationAtNow?: number;
  /** Whether the next assessment interval (30 min) is overdue. */
  isAssessmentDue: boolean;
  /** Minutes since the last encounter, with or without a dilation reading. */
  minutesSinceLastEntry?: number;
  /** When the last encounter took place. */
  lastEntryAt?: Date;
}

/** Assessment interval: 30 minutes during active labour (WHO standard). */
const ASSESSMENT_INTERVAL_MIN = 30;

/**
 * Computes the expected dilation on the WHO Alert Line at a given elapsed time.
 *
 * Formula:
 *   dilationAtT = startDilationCm + (elapsedHours × cmPerHour)
 *   Capped at 10 cm.
 */
function alertLineDilation(elapsedMs: number, startDilationCm: number, cmPerHour: number): number {
  const elapsedHours = elapsedMs / (1000 * 60 * 60);
  return Math.min(10, startDilationCm + elapsedHours * cmPerHour);
}

/**
 * Computes the expected dilation on the WHO Action Line.
 * The Action Line is identical in slope to the Alert Line but shifted
 * `actionLineOffsetHours` to the right.
 *
 *   actionLineDilation(t) = alertLineDilation(t - offset)
 *   i.e. alertLine starts offsetHours later than the Alert Line.
 */
function actionLineDilation(elapsedMs: number, startDilationCm: number, cmPerHour: number, actionLineOffsetHours: number): number {
  const offsetMs = actionLineOffsetHours * 60 * 60 * 1000;
  const adjustedElapsedMs = elapsedMs - offsetMs;
  if (adjustedElapsedMs < 0) return 0; // action line hasn't started yet
  return alertLineDilation(adjustedElapsedMs, startDilationCm, cmPerHour);
}

/**
 * Core Clinical Decision Support hook for the WHO Electronic Partograph.
 *
 * Given the list of partograph encounters (oldest-first), alert/action line config,
 * and delivery status, it computes the current CDS status:
 *
 *  0. Checks if delivery has occurred (Stage 3 recorded). If delivered, active labour
 *     is concluded and intrapartum alerts ("Update Due", "Action Line") are suppressed.
 *  1. Finding T₀: the time of the FIRST encounter where dilation ≥ startDilationCm.
 *  2. Finding the most recent dilation reading. An entry without one (e.g. fetal heart rate only)
 *     says nothing about progress, so a crossed line stays crossed until a new reading or delivery.
 *  3. Computing where the Alert and Action lines were when that reading was taken.
 *  4. Comparing the reading against those reference lines.
 *  5. Checking whether the last entry is >30 minutes ago (triggers "Update Due" if within lines).
 */
export function usePartographAlerts(
  encounters: PartographEncounter[],
  config: EPartographConfig,
  isDelivered = false,
): PartographAlertResult {
  return useMemo(() => {
    // 0. If delivery has already occurred, active labour has completed.
    // Suppress all intrapartum alerts (Update Due, Alert Line, Action Line).
    if (isDelivered) {
      return {
        status: 'delivered',
        isAssessmentDue: false,
      };
    }

    const noData: PartographAlertResult = { status: 'none', isAssessmentDue: false };

    if (!encounters.length) return noData;

    const { startDilationCm, cmPerHour, actionLineOffsetHours } = config.alertLine;
    const cervicalDilationUuid = config.concepts.cervicalDilationUuid;

    if (!cervicalDilationUuid) return noData;

    // --- 1 & 2. Find T₀ (first dilation ≥ startDilationCm) and the most recent reading since ---
    let t0: Date | undefined;
    let dilationReadAt: Date | undefined;
    let currentDilationCm: number | undefined;
    for (const enc of encounters) {
      const dilation = getNumericObsValue(findObs(enc, cervicalDilationUuid));
      if (dilation === null) continue;

      const readAt = new Date(enc.encounterDatetime);
      // Below the start, a reading before T₀ or at the same time belongs to the latent phase.
      if (dilation < startDilationCm && (!t0 || readAt.getTime() === t0.getTime())) continue;

      t0 ??= readAt;
      // The order of readings with the same time is not known: keep the lowest, so that a crossed
      // line is never hidden.
      const sameTime = readAt.getTime() === dilationReadAt?.getTime();
      currentDilationCm = sameTime ? Math.min(currentDilationCm, dilation) : dilation;
      dilationReadAt = readAt;
    }

    // No T₀ yet — labour hasn't entered active phase.
    if (!t0) return noData;

    // --- 3. Determine assessment overdue status ---
    const now = new Date();
    const lastEntryAt = new Date(encounters[encounters.length - 1].encounterDatetime);
    const minutesSinceLastEntry = (now.getTime() - lastEntryAt.getTime()) / (1000 * 60);
    const isAssessmentDue = minutesSinceLastEntry > ASSESSMENT_INTERVAL_MIN;

    // --- 4. Compute Alert/Action line values at the time of the reading ---
    const elapsedAtReadingMs = dilationReadAt.getTime() - t0.getTime();
    const alertAtReading = alertLineDilation(elapsedAtReadingMs, startDilationCm, cmPerHour);
    const actionAtReading = actionLineDilation(elapsedAtReadingMs, startDilationCm, cmPerHour, actionLineOffsetHours);

    // --- 5. Compare the reading against the reference lines ---
    let status: PartographAlertStatus;
    if (actionAtReading > 0 && currentDilationCm <= actionAtReading) {
      status = 'action'; // Action Line Reached — immediate clinical intervention
    } else if (currentDilationCm < alertAtReading) {
      status = 'alert'; // Alert Line crossed — labour requires review
    } else if (isAssessmentDue) {
      status = 'due'; // Labour is within lines but next assessment is overdue
    } else {
      status = 'normal'; // Labour progressing normally
    }

    return {
      status,
      t0,
      currentDilationCm,
      dilationReadAt,
      alertLineDilationAtNow: alertAtReading,
      isAssessmentDue,
      minutesSinceLastEntry,
      lastEntryAt,
    };
  }, [encounters, config, isDelivered]);
}

/**
 * Generates chart-ready points for the WHO Alert Line.
 *
 * As a straight reference line (slope = cmPerHour), it only requires its start point
 * (T₀, startDilationCm) and end point (T₀ + hoursToComplete, 10 cm). This ensures a clean,
 * continuous reference guideline without artificial intermediate scatter points.
 */
export function generateAlertLinePoints(
  t0: Date,
  startDilationCm: number,
  cmPerHour: number,
): Array<{ x: Date; y: number }> {
  const hoursToComplete = (10 - startDilationCm) / cmPerHour;
  const totalMs = hoursToComplete * 60 * 60 * 1000;

  return [
    { x: t0, y: startDilationCm },
    { x: new Date(t0.getTime() + totalMs), y: 10 },
  ];
}

/**
 * Generates chart-ready points for the WHO Action Line.
 * Same slope as Alert Line, shifted `actionLineOffsetHours` to the right.
 */
export function generateActionLinePoints(
  t0: Date,
  startDilationCm: number,
  cmPerHour: number,
  actionLineOffsetHours: number,
): Array<{ x: Date; y: number }> {
  const offsetMs = actionLineOffsetHours * 60 * 60 * 1000;
  const actionT0 = new Date(t0.getTime() + offsetMs);
  return generateAlertLinePoints(actionT0, startDilationCm, cmPerHour);
}
