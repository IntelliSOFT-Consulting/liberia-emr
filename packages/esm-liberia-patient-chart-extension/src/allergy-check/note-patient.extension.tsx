import { useEffect } from 'react';
import { setCurrentPatient } from './current-patient';

/** Shows nothing. See current-patient.ts. */
const NotePatient: React.FC<{ patientUuid?: string }> = ({ patientUuid }) => {
  useEffect(() => setCurrentPatient(patientUuid), [patientUuid]);
  return null;
};

export default NotePatient;
