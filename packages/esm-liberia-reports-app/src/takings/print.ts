/** What the paper needs. The page's own styles are for the screen and hide behind the app's frame. */
const STYLE = `
  body { font: 11pt sans-serif; color: #000; margin: 0; }
  h1 { font-size: 16pt; margin: 0 0 6pt; }
  h2 { font-size: 12pt; margin: 14pt 0 4pt; }
  p { margin: 2pt 0; }
  table { border-collapse: collapse; width: 100%; }
  caption { display: none; }
  thead { display: table-header-group; }
  tr { break-inside: avoid; }
  th, td { border: 1px solid #888; padding: 3pt 5pt; text-align: left; }
  [data-amount] { text-align: right; white-space: nowrap; }
  [data-count] { break-inside: avoid; margin-top: 18pt; }
  [data-count] p { margin: 16pt 0; }
`;

/** Prints one part of the page by itself, from a frame that is removed afterwards. */
export function printPart(part: HTMLElement, title: string) {
  const frame = document.createElement('iframe');
  frame.setAttribute('aria-hidden', 'true');
  frame.style.cssText = 'position:fixed;width:0;height:0;border:0';
  document.body.appendChild(frame);
  const paper = frame.contentDocument;
  paper.title = title;
  const style = paper.createElement('style');
  style.textContent = STYLE;
  paper.head.appendChild(style);
  const copy = paper.importNode(part, true);
  copy.querySelectorAll('[data-paper-only]').forEach((element) => element.removeAttribute('hidden'));
  copy.querySelectorAll('[data-screen-only]').forEach((element) => element.remove());
  paper.body.appendChild(copy);
  frame.contentWindow.addEventListener('afterprint', () => frame.remove());
  frame.contentWindow.focus();
  frame.contentWindow.print();
}
