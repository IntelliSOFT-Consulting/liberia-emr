import { Type } from '@openmrs/esm-framework';

const uuid = (description: string) => ({ _type: Type.String, _default: '', _description: description });
const list = (description: string) => ({
  _type: Type.Array, _elements: { _type: Type.String }, _default: [], _description: description,
});

const letterSchema = {
  encounterTypeUuid: uuid('Encounter type that the form saves. Empty: this document is not offered.'),
  formUuids: list('Every version of the form, the current one and the earlier ones.'),
  keyQuestions: list('Ids of the form questions that print "Not recorded" when blank. Other blank questions are left out.'),
  keyQuestionsWhen: {
    _type: Type.Array,
    _default: [],
    _description: 'More key questions, for a form that asks them only after some answers of another question.',
    _elements: {
      _type: Type.Object,
      question: { _type: Type.String, _description: 'Id of the question that decides.' },
      answers: list('Concept UUIDs of its answers.'),
      keyQuestions: list('Ids of the questions that are key after one of these answers.'),
    },
  },
  leaveOut: list('Ids of the questions that this document does not print. When one has an answer, the document names it.'),
};

/** The questions, their order and their labels come from the form that the record was saved with. */
export const printLettersConfigSchema = {
  healthFacilityTagUuid: uuid('Location tag of a facility. The facility is the first tagged location at or above the encounter location.'),
  referral: letterSchema,
  dischargeSummary: letterSchema,
};

export interface LetterConfig {
  encounterTypeUuid: string;
  formUuids: string[];
  keyQuestions: string[];
  keyQuestionsWhen: Array<{ question: string; answers: string[]; keyQuestions: string[] }>;
  leaveOut: string[];
}

export type LetterKind = 'referral' | 'dischargeSummary';

export type PrintLettersConfig = Record<LetterKind, LetterConfig> & { healthFacilityTagUuid: string };
