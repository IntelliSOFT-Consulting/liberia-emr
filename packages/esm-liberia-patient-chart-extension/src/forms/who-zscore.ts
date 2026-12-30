/**
 * The WHO Child Growth Standards z-score, from the L (power), M (median) and S (coefficient of
 * variation) of the standard. Shared by the Triage W/Z display and the growth chart, so the two
 * cannot show different numbers for the same measurement.
 */
export interface Lms {
  l: number;
  m: number;
  s: number;
}

/** MariaDB ROUND(x, places): half away from zero. */
export function roundHalfAwayFromZero(value: number, places: number): number {
  const factor = 10 ** places;
  const scaled = value * factor;
  const sign = scaled < 0 ? -1 : 1;
  return (sign * Math.round(Math.abs(scaled))) / factor;
}

/** The measurement that has this z-score: how the lines of a growth chart are drawn. */
export function valueAtZ({ l, m, s }: Lms, z: number): number {
  return m * Math.pow(1 + l * s * z, 1 / l);
}

/**
 * Rounded to 2 decimals; null when it cannot be worked out.
 *
 * `weightBased` applies WHO's rule for the skewed, weight-based indicators: beyond 3 SD the score
 * grows by the distance between the 2 and 3 SD values. WHO does not apply it to length/height and
 * head circumference.
 */
export function zScore(value: number, lms: Lms, weightBased: boolean): number | null {
  const { l, m, s } = lms;
  if (!(value > 0) || l === 0 || m === 0 || s === 0) {
    return null;
  }
  let z = (Math.pow(value / m, l) - 1) / (s * l);
  if (weightBased && z > 3) {
    const sd3 = valueAtZ(lms, 3);
    z = 3 + (value - sd3) / (sd3 - valueAtZ(lms, 2));
  } else if (weightBased && z < -3) {
    const sd3 = valueAtZ(lms, -3);
    z = -3 + (value - sd3) / (valueAtZ(lms, -2) - sd3);
  }
  return Number.isFinite(z) ? roundHalfAwayFromZero(z, 2) : null;
}
