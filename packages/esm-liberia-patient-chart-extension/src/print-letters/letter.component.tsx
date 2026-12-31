import React, { type ReactNode } from 'react';
import type { TFunction } from 'react-i18next';
import { hiddenText } from '../sensitive-values/sensitive-values';
import type { Item, Letter } from './letter';
import { letterStyle, pageMargins } from './letter-style';

interface LetterProps {
  letter: Letter;
  title: string;
  /** Whether this browser can number the pages. */
  canNumberPages: boolean;
  t: TFunction;
}

/** Above this many characters a line may be split over two pages. It is about a third of a page. */
const SHORT_LINE = 1200;

/** Text of the record. The browser works out the direction of its script. */
const Recorded: React.FC<{ children: ReactNode }> = ({ children }) => <bdi>{children}</bdi>;

/** One saved record on paper. */
const PrintedLetter: React.FC<LetterProps> = ({ letter, title, canNumberPages, t }) => {
  const notRecorded = <span className="none">{t('printNotRecorded', 'Not recorded')}</span>;
  const instead = (state: Item['state']) =>
    state === 'hidden' ? <span className="none">{hiddenText}</span>
      : state === 'notLoaded' ? <span className="none">{t('printNotLoaded', 'Could not be loaded')}</span>
        : notRecorded;
  const sexes: Record<string, string> = {
    M: t('printMale', 'Male'), F: t('printFemale', 'Female'), O: t('printOther', 'Other'), U: t('printUnknown', 'Unknown'),
  };
  const estimated = letter.isBirthDateEstimated ? ` (${t('printEstimated', 'estimated')})` : '';

  const problems = [
    !letter.hasForm && t('printNoForm', 'The questions of the form could not be loaded. All saved answers are listed, under the names of their concepts.'),
    !letter.diagnosesLoaded && t('printNoDiagnoses', 'The diagnoses could not be loaded.'),
    !letter.providers && t('printNoProviders', 'The provider could not be loaded.'),
    !letter.isFacilityKnown && t('printNoFacility', 'The facility could not be worked out from the location of the record.'),
    !canNumberPages && t('printNoNumbers', 'This browser cannot number the pages. Count them before the document leaves.'),
  ].filter(Boolean);

  const row = (item: Item, key: number) => (
    <div className="row" key={key}>
      <div className="label">{item.label}</div>
      <div className="value">
        {item.state === 'recorded'
          ? item.values.map((value, index) => <div key={index}><Recorded>{value}</Recorded></div>)
          : instead(item.state)}
      </div>
    </div>
  );
  const long = (item: Item, key: number) => (
    <div className="long" key={key}>
      <p className="label">{item.label}</p>
      {item.state === 'recorded'
        ? item.values.flatMap((value) => value.split(/\r?\n/)).map((line, index) => (
          <p key={index} dir="auto" className={`${index ? '' : 'first '}${line.length < SHORT_LINE ? 'line' : ''}`}>{line || '\u00a0'}</p>
        ))
        : <p className="first">{instead(item.state)}</p>}
    </div>
  );

  const [provider, ...others] = letter.providers ?? [];
  return (
    <>
      <style dangerouslySetInnerHTML={{ __html: letterStyle + pageMargins({
        draft: t('printDraft', 'Draft layout, not yet approved by the Ministry of Health'),
        page: t('printPage', 'Page'),
        of: t('printOf', 'of'),
      }) }} />
      <table className="frame">
        <thead>
          <tr><td>
            <div className="running">
              <span><b><Recorded>{letter.name}</Recorded></b></span>
              <span>{letter.identifier.type}: <b><Recorded>{letter.identifier.value}</Recorded></b></span>
            </div>
          </td></tr>
        </thead>
        <tfoot>
          <tr><td>
            <div className="foot">
              {t('printedByAt', 'Printed by')} <Recorded>{letter.printedBy}</Recorded>, {letter.printedAt}
              {letter.form && <> · {t('printForm', 'Form:')} {letter.form}</>}
            </div>
          </td></tr>
        </tfoot>
        <tbody>
          <tr><td>
            <div className="heading">
              <p>Republic of Liberia</p>
              <p>Ministry of Health</p>
              <p className="facility"><Recorded>{letter.facility ?? notRecorded}</Recorded></p>
              {letter.service && <p><Recorded>{letter.service}</Recorded></p>}
              <h1>{title}</h1>
            </div>

            {problems.length > 0 && (
              <div className="notice">
                <p><b>{t('printIncomplete', 'This document is not complete.')}</b></p>
                {problems.map((problem, index) => <p key={index}>{problem}</p>)}
              </div>
            )}
            {letter.hasHiddenValues && (
              <div className="notice">
                <p><b>{t('printHidden', 'Some values of this record are hidden and are not on this document. They were recorded: do not read them as absent. Ask the facility named above.')}</b></p>
              </div>
            )}

            <table className="client">
              <tbody>
                <tr>
                  <td colSpan={2}>{t('printName', 'Name:')} <b><Recorded>{letter.name}</Recorded></b></td>
                </tr>
                <tr>
                  <td>{letter.identifier.type}: <b><Recorded>{letter.identifier.value}</Recorded></b></td>
                  <td>{t('printSex', 'Sex:')} {letter.sex ? <b>{sexes[letter.sex] ?? letter.sex}</b> : notRecorded}</td>
                </tr>
                <tr>
                  <td>{t('printBirthDate', 'Date of birth:')} {letter.birthDate ? <b>{letter.birthDate}{estimated}</b> : notRecorded}</td>
                  <td>{t('printAge', 'Age on the date of this record:')} {letter.age ? <b>{letter.age}{estimated}</b> : notRecorded}</td>
                </tr>
                {letter.date && (
                  <tr>
                    <td colSpan={2}>{t('printDate', 'Date of this record:')} <b>{letter.date}</b></td>
                  </tr>
                )}
              </tbody>
            </table>

            {letter.sections.map((section, index) => (
              <section key={index}>
                {section.label && <h2>{section.label}</h2>}
                {section.items.map((item, at) => (item.isLong ? long(item, at) : row(item, at)))}
              </section>
            ))}

            {letter.notPrinted.length > 0 && (
              <p className="small">
                {t('printLeftOut', 'Also in the record, not on this document:')} {letter.notPrinted.join('; ')}.
              </p>
            )}

            <div className="sign">
              <p>
                {t('printProvider', 'Provider:')}{' '}
                {!letter.providers ? instead('notLoaded') : provider ? <b><Recorded>{provider}</Recorded></b> : notRecorded}
              </p>
              {others.length > 0 && <p>{t('printOthers', 'Also added to this record:')} <Recorded>{others.join(', ')}</Recorded></p>}
              <div className="blanks">
                <div>{t('printSignName', 'Name and position')}</div>
                <div>{t('printSignature', 'Signature')}</div>
                <div>{t('printSignDate', 'Date')}</div>
              </div>
            </div>
          </td></tr>
        </tbody>
      </table>
    </>
  );
};

export default PrintedLetter;
