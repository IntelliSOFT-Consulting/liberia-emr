/**
 * The page. The letter is alone in a frame of its own, so no style of the chart reaches it. A4, black on
 * white, and only fonts of the computer: the browser finds one for any script.
 */
export const letterStyle = `
@page { size: A4; margin: 16mm 15mm 15mm; }
html { font: 11pt/1.4 Arial, "Liberation Sans", "Noto Sans", sans-serif; color: #000; background: #fff; }
body, h1, h2, h3, p, table, dl, dd { margin: 0; }
* { box-sizing: border-box; overflow-wrap: anywhere; }
table { border-collapse: collapse; width: 100%; table-layout: fixed; }
th, td { padding: 0; text-align: start; vertical-align: top; font-weight: inherit; }

/* The frame's head and foot repeat on every page. */
.frame > thead td { padding-bottom: 4mm; }
.frame > tfoot td { padding-top: 3mm; }
.running { display: flex; justify-content: space-between; gap: 6mm; border-bottom: 0.5pt solid #000; padding-bottom: 1mm; font-size: 9.5pt; }
.running b { font-size: 10.5pt; }
.running span:last-child { flex: none; max-width: 45%; }
.foot { border-top: 0.5pt solid #000; padding-top: 1mm; font-size: 8.5pt; }

.heading { text-align: center; }
.heading h1 { font-size: 17pt; line-height: 1.25; margin-top: 3mm; }
.heading .facility { font-size: 13pt; font-weight: bold; }
.notice { border: 1pt solid #000; padding: 2mm 3mm; margin-top: 4mm; break-inside: avoid; }
.notice p + p { margin-top: 1mm; }
.client { margin-top: 5mm; border: 1pt solid #000; }
/* A border at the very edge of the page area is cut off. */
.notice, .client { width: calc(100% - 2pt); margin-inline: 1pt; }
.client td { padding: 1mm 3mm; }

section { margin-top: 4mm; }
h2 { font-size: 12.5pt; border-bottom: 1pt solid #000; margin-top: 6mm; break-after: avoid; }
.row { display: flex; gap: 4mm; padding: 1.2mm 0; border-bottom: 0.5pt solid #999; break-inside: avoid; }
.row .label { flex: 0 0 38%; }
.row .value { flex: 1; min-width: 0; font-weight: bold; }
.long { margin-top: 4mm; }
.long + .row { margin-top: 4mm; }
.long .label { font-weight: bold; break-after: avoid; }
/* One line of the answer is one paragraph. A short one, such as a medicine, stays on one page. */
.long p { orphans: 3; widows: 3; white-space: pre-wrap; }
.long p.line { break-inside: avoid; }
.long p.first { break-before: avoid; }
.none { font-style: italic; font-weight: normal; }
.small { font-size: 9.5pt; margin-top: 4mm; }

.sign { margin-top: 8mm; break-inside: avoid; }
.sign .blanks { display: flex; gap: 6mm; margin-top: 14mm; }
.sign .blanks div { border-top: 0.75pt solid #000; padding-top: 1mm; font-size: 9.5pt; flex: 3; }
.sign .blanks div:last-child { flex: 2; }
`;

/** Text for the content of a margin box. Every character but letters and digits is written as a code. */
const cssText = (text: string) =>
  `"${text.replace(/[^\p{L}\p{N} ]/gu, (character) => `\\${character.codePointAt(0)?.toString(16)} `)}"`;

/**
 * The margin of every page. With text of its own at the top and the bottom, the browser does not print the
 * title and the address of the chart there.
 */
export const pageMargins = ({ draft, page, of }: { draft: string; page: string; of: string }) => `
@page {
  @top-center { content: ${cssText(draft)}; font: 9pt Arial, "Liberation Sans", "Noto Sans", sans-serif; }
  @bottom-right { content: ${cssText(page)} " " counter(page) " " ${cssText(of)} " " counter(pages); font: 9pt Arial, "Liberation Sans", "Noto Sans", sans-serif; }
}`;
