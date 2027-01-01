import React from 'react';
import type { TFunction } from 'react-i18next';
import { letterStyle, pageMargins } from '../print-letters/letter-style';
import { hiddenText } from '../sensitive-values/sensitive-values';
import type { Line, Problem, Sheet } from './notification';

const style = `
.running span:last-child { max-width: 70%; white-space: nowrap; }
.number { text-align: center; font-size: 14pt; margin-top: 2mm; }
.row .value.write { border-bottom: 0.75pt solid #000; min-height: 6mm; }
.blanks { flex-wrap: wrap; row-gap: 14mm; }
.sign .blanks div, .sign .blanks div:last-child { flex: 1 0 40%; }
`;

const Recorded: React.FC<{ children: React.ReactNode }> = ({ children }) => <bdi>{children}</bdi>;

interface SheetProps {
  sheet: Sheet;
  number: string;
  /** Absent on the first print. */
  reprint: { count: number; reason: string } | null;
  printedBy: string;
  printedAt: string;
  canNumberPages: boolean;
  t: TFunction;
}

/** One birth or death notification on paper. The layout is that of the configuration, and all of it is text. */
const PrintedNotification: React.FC<SheetProps> = ({ sheet, number, reprint, printedBy, printedAt, canNumberPages, t }) => {
  const standIn = t('notificationStandIn', 'Stand-in layout. This is not the official form of the Ministry of Health.');
  const instead: Record<Exclude<Line['state'], 'recorded'>, string> = {
    blank: t('printNotRecorded', 'Not recorded'),
    notAsked: t('notificationNotAsked', 'Not asked on this version of the form'),
    notLoaded: t('printNotLoaded', 'Could not be loaded'),
    hidden: hiddenText,
  };
  const problems: Record<Problem, string> = {
    noFacility: t('printNoFacility', 'The facility could not be worked out from the location of the record.'),
    severalDeaths: t('notificationOtherDeath', 'The client has another Death Notification with its own number. Only one of them can be right.'),
    notMarkedDead: t('notificationNotDead', 'The client is not marked as deceased in the chart.'),
    otherDateOfDeath: t('notificationOtherDate', 'The chart has another date of death. Correct one of them, then print again.'),
  };
  const row = ({ label, writeIn, state, values }: Line, key: number) => (
    <div className="row" key={key}>
      <div className="label">{label}</div>
      {state === 'recorded'
        ? <div className="value">{values.map((value, index) => <div key={index}><Recorded>{value}</Recorded></div>)}</div>
        : writeIn && (state === 'blank' || state === 'notAsked')
          ? <div className="value write" />
          : <div className="value"><span className="none">{instead[state]}</span></div>}
    </div>
  );
  return (
    <>
      <style dangerouslySetInnerHTML={{ __html: letterStyle + style + pageMargins({
        draft: sheet.isOfficial ? '' : standIn, page: t('printPage', 'Page'), of: t('printOf', 'of'),
      }) }} />
      <table className="frame">
        <thead>
          <tr><td>
            <div className="running">
              <span><b><Recorded>{sheet.client}</Recorded></b></span>
              <span>{t('notificationNumber', 'Notification number')}: <b>{number}</b></span>
            </div>
          </td></tr>
        </thead>
        <tfoot>
          <tr><td>
            <div className="foot">
              {t('printedByAt', 'Printed by')} <Recorded>{printedBy}</Recorded>, {printedAt} · {t('printForm', 'Form:')} {sheet.form}
            </div>
          </td></tr>
        </tfoot>
        <tbody>
          <tr><td>
            <div className="heading">
              {sheet.heading.map((line, index) => <p key={index}>{line}</p>)}
              <h1>{sheet.title}</h1>
            </div>
            <p className="number">{t('notificationNumber', 'Notification number')}: <b>{number}</b></p>
            {!sheet.isOfficial && <div className="notice"><p><b>{standIn}</b></p></div>}
            {reprint && (
              <div className="notice">
                <p><b>{t('notificationReprint', 'Reprint {{count}}. The number is the same as before.', { count: reprint.count })}</b></p>
                <p>{t('notificationReason', 'Reason:')} <Recorded>{reprint.reason}</Recorded></p>
              </div>
            )}
            {sheet.problems.length > 0 && (
              <div className="notice">
                <p><b>{t('notificationCheck', 'Check this before the paper leaves:')}</b></p>
                {sheet.problems.map((problem) => <p key={problem}>{problems[problem]}</p>)}
              </div>
            )}
            {!canNumberPages && (
              <div className="notice"><p>{t('printNoNumbers', 'This browser cannot number the pages. Count them before the document leaves.')}</p></div>
            )}
            {sheet.hasHiddenValues && (
              <div className="notice"><p><b>{t('notificationHidden', 'Some values of this record are hidden and are not on this document. They were recorded: do not read them as absent.')}</b></p></div>
            )}
            {sheet.sections.map((section, index) => (
              <section key={index}>
                {section.label && <h2>{section.label}</h2>}
                {section.lines.map(row)}
              </section>
            ))}
            {sheet.signatures.length > 0 && (
              <div className="sign"><div className="blanks">{sheet.signatures.map((label, index) => <div key={index}>{label}</div>)}</div></div>
            )}
          </td></tr>
        </tbody>
      </table>
    </>
  );
};

export default PrintedNotification;
