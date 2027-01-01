import { Type } from '@openmrs/esm-framework';

const text = (description: string) => ({ _type: Type.String, _default: '', _description: description });
const texts = (description: string) => ({
  _type: Type.Array, _elements: { _type: Type.String }, _default: [], _description: description,
});

const templateSchema = {
  isOfficial: {
    _type: Type.Boolean,
    _default: false,
    _description: 'Whether the Ministry has approved this layout as its official form. Until then every page says that it is not.',
  },
  title: text('Title of the form.'),
  heading: texts('Lines above the title, such as the country and the ministry.'),
  sections: {
    _type: Type.Array,
    _default: [],
    _description: 'The layout: sections and lines in the order of the paper. Text only. HTML and scripts are printed as text.',
    _elements: {
      _type: Type.Object,
      label: text('Heading of the section.'),
      hideWhenBlank: {
        _type: Type.Boolean,
        _default: false,
        _description: 'Leaves the section out when none of its lines has a value. A hidden value counts as one.',
      },
      lines: {
        _type: Type.Array,
        _default: [],
        _elements: {
          _type: Type.Object,
          label: text('Text before the value.'),
          from: texts(
            'Where the value comes from: the id of a question of the form, or one of the names in the README. The first one that has a value is printed.',
          ),
          writeIn: {
            _type: Type.Boolean,
            _default: false,
            _description: 'Prints a line to write on when there is no value, in place of "Not recorded".',
          },
        },
      },
    },
  },
  signatures: texts('Labels of the lines at the end: who signs, stamp, date.'),
};

export const vitalNotificationsConfigSchema = {
  nationalIdentifierTypeUuid: text('Identifier type of the national ID.'),
  phoneAttributeTypeUuid: text('Person attribute type of the telephone number.'),
  laborEncounterTypeUuid: text('Encounter type of the labor forms. The delivery method is read from the same visit.'),
  deliveryMethodConceptUuid: text('Question for the delivery method.'),
  dateOfDeathQuestion: text('Id of the question for the date of death, which is compared with the chart.'),
  birth: templateSchema,
  death: templateSchema,
};

export interface TemplateLine {
  label: string;
  from: string[];
  writeIn: boolean;
}

export interface NotificationTemplate {
  isOfficial: boolean;
  title: string;
  heading: string[];
  sections: Array<{ label: string; hideWhenBlank: boolean; lines: TemplateLine[] }>;
  signatures: string[];
}

export interface VitalNotificationsConfig {
  nationalIdentifierTypeUuid: string;
  phoneAttributeTypeUuid: string;
  laborEncounterTypeUuid: string;
  deliveryMethodConceptUuid: string;
  dateOfDeathQuestion: string;
  birth: NotificationTemplate;
  death: NotificationTemplate;
}
