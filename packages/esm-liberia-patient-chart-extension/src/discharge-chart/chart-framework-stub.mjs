export * from '../liberia-obs-widget/rbs-framework-stub.mjs';

const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** "30-Dec-2026" in UTC, so that the tests read the same everywhere. */
export function formatDate(value) {
  const date = new Date(value);
  return `${String(date.getUTCDate()).padStart(2, '0')}-${months[date.getUTCMonth()]}-${date.getUTCFullYear()}`;
}
export const formatDatetime = (value) => `${formatDate(value)}, ${new Date(value).toISOString().slice(11, 16)}`;
export const useSession = () => globalThis.__session ?? {};
export const userHasAccess = (privilege, user) => Boolean(user?.privileges?.includes(privilege));
