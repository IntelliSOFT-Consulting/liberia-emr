/**
 * The WHO age tables. The data files, their licence and their source are in who-growth-standards/.
 * They are loaded only when a child's chart needs them, as a file of their own.
 */
export interface GrowthTables {
  weightForAge: WhoAgeRow[];
  lengthHeightForAge: WhoAgeRow[];
  headCircumferenceForAge: WhoAgeRow[];
}

/** sex, age in days, L, M, S; the length/height table adds which of the two it is. */
export type WhoAgeRow = [string, number, number, number, number, string?];

export async function loadGrowthTables(): Promise<GrowthTables> {
  const [weight, height, head] = await Promise.all([
    import('../../who-growth-standards/weight-for-age.json', { with: { type: 'json' } }),
    import('../../who-growth-standards/length-height-for-age.json', { with: { type: 'json' } }),
    import('../../who-growth-standards/head-circumference-for-age.json', { with: { type: 'json' } }),
  ]);
  return {
    weightForAge: weight.default as unknown as WhoAgeRow[],
    lengthHeightForAge: height.default as unknown as WhoAgeRow[],
    headCircumferenceForAge: head.default as unknown as WhoAgeRow[],
  };
}
