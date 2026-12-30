/** The English text, with its values filled in. */
export function useTranslation() {
  return {
    t: (key, fallback, values = {}) =>
      (typeof fallback === 'string' ? fallback : key).replace(/\{\{(\w+)\}\}/g, (_token, name) => values[name]),
  };
}

export function I18nextProvider({ children }) {
  return children;
}
