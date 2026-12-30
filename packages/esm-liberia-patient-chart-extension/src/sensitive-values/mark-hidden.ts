import { hiddenText } from './sensitive-values';

/** The style sheet draws the blurred bar on elements with this attribute. */
export const hiddenAttribute = 'data-liberia-sensitive-hidden';

/** The element's own text only. An element further up holds it too, and must not be marked. */
const isPlaceholder = (node: Node) => node.nodeType === Node.TEXT_NODE && Boolean(node.nodeValue?.includes(hiddenText));

function mark(root: Node) {
  const texts = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  for (let text: Node | null = root.nodeType === Node.TEXT_NODE ? root : texts.nextNode(); text; text = texts.nextNode()) {
    const parent = text.parentElement;
    // An attribute only: adding or moving an element would break the screen that owns this one.
    parent?.toggleAttribute(hiddenAttribute, Array.from(parent.childNodes).some(isPlaceholder));
  }
}

/** Marks the placeholder wherever a screen shows it, also in apps that know nothing about it. */
export function markHiddenValues(root: HTMLElement = document.body): () => void {
  mark(root);
  const observer = new MutationObserver((changes) => {
    for (const change of changes) {
      if (change.type === 'characterData') mark(change.target);
      else change.addedNodes.forEach(mark);
    }
  });
  observer.observe(root, { childList: true, characterData: true, subtree: true });
  return () => observer.disconnect();
}
