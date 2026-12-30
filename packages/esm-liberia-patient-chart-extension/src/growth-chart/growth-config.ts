import { Type } from '@openmrs/esm-framework';

const concept = (description: string) => ({ _type: Type.String, _default: '', _description: description });

/** Concept UUIDs come from the content packages. An empty one leaves that measurement out. */
export const growthConfigSchema = {
  weightConceptUuid: concept('Weight in kg.'),
  heightConceptUuid: concept('Length or height in cm.'),
  birthWeightConceptUuid: concept('Birth weight in kg. Shown at age 0, whatever day it was recorded.'),
  headCircumferenceConceptUuid: concept('Head circumference in cm.'),
  oedemaConceptUuid: concept(
    'Bilateral pitting oedema. WHO gives no weight-based z-score to a child who has it.',
  ),
  noOedemaConceptUuid: concept('The answer to oedemaConceptUuid that means there is none.'),
};

export interface GrowthConfig {
  weightConceptUuid: string;
  heightConceptUuid: string;
  birthWeightConceptUuid: string;
  headCircumferenceConceptUuid: string;
  oedemaConceptUuid: string;
  noOedemaConceptUuid: string;
}
