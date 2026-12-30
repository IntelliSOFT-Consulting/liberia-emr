import { holdsHiddenValue } from '../sensitive-values/sensitive-values.ts';
import type { FhirImmunization, NationalEncounter } from './history';

export type Page = {
  resourceType?: string;
  type?: string;
  total?: number;
  entry?: Array<{ resource: unknown }>;
  link?: Array<{ relation: string; url: string }>;
  results?: unknown[];
  links?: Array<{ rel: string; uri: string }>;
};

type FetchPage = (url: string) => Promise<Page>;

const local = 'http://openmrs.local';

/** Path from the API root ("/ws/..."), dropping the server's host and context path. */
function apiPath(url: URL) {
  const at = url.pathname.indexOf('/ws/');
  return at < 0 ? url.pathname : url.pathname.slice(at);
}

/**
 * Every page of a list, or an error: a first page is not evidence that a later record is absent.
 * URLs must be context-relative; server-built next links are re-rooted onto the same
 * API path, so pages are only ever fetched from this OpenMRS instance.
 */
export async function allPages<T>(
  initialUrl: string, fhir: boolean, fetchPage: (url: string) => Promise<Page>,
): Promise<T[]> {
  const records: unknown[] = [];
  const seen = new Set<string>();
  const scope = apiPath(new URL(initialUrl, local));
  // FHIR continuation links (`?_getpages=`) sit at the FHIR root, not the resource path.
  const allowed = fhir ? [scope, scope.slice(0, scope.lastIndexOf('/'))] : [scope];
  let url: string | undefined = initialUrl;
  let expectedTotal: number | undefined;
  while (url) {
    if (seen.has(url)) throw new Error('Repeated history pagination link');
    seen.add(url);
    const page = await fetchPage(url);
    // A hidden record is not evidence that a dose is absent.
    if (holdsHiddenValue(page)) throw new Error('The history holds hidden sensitive values');
    if (fhir) {
      if (page.resourceType !== 'Bundle' || page.type !== 'searchset' ||
        (page.entry !== undefined && !Array.isArray(page.entry))) throw new Error('Invalid Immunization history response');
      if (expectedTotal === undefined) expectedTotal = page.total;
      records.push(...(page.entry ?? []).map((entry) => entry.resource));
    } else {
      if (!Array.isArray(page.results)) throw new Error('Invalid national history response');
      records.push(...page.results);
    }
    const next = fhir ? page.link?.filter((link) => link.relation === 'next').map((link) => link.url)
      : page.links?.filter((link) => link.rel === 'next').map((link) => link.uri);
    if (next && (next.length > 1 || next.some((link) => !link))) throw new Error('Ambiguous next history page');
    const href = next?.[0];
    if (!href) url = undefined;
    else {
      const resolved = new URL(href, new URL(url, local));
      const path = apiPath(resolved);
      if (!allowed.includes(path)) throw new Error('Invalid history pagination link');
      url = `${path}${resolved.search}`;
    }
  }
  if (fhir && expectedTotal !== undefined && records.length !== expectedTotal) throw new Error('Incomplete Immunization history');
  return records as T[];
}

/** Pagination is mandatory: a first page is not evidence that a later dose is absent. */
export async function loadHistory(
  fhirUrl: string, encounterUrl: string, fetchPage: FetchPage,
) {
  const [fhir, encounters] = await Promise.all([
    allPages<FhirImmunization>(fhirUrl, true, fetchPage),
    loadEncounters(encounterUrl, fetchPage),
  ]);
  return { fhir, encounters };
}

/** Every page of an encounter list, for readers that do not need the FHIR Immunization history. */
export async function loadEncounters(encounterUrl: string, fetchPage: FetchPage) {
  return allPages<NationalEncounter>(encounterUrl, false, fetchPage);
}

/**
 * The FHIR Immunization search and national/ANC encounter list URLs that every
 * sequencing-aware save gate reads. One shape for Pediatric Pfizer, Td, and any
 * later gate, so pagination and encounter representation do not drift apart.
 *
 * `encounterType` and `form.name`/`form.display` are included even though dose
 * sequencing itself only reads `form.uuid`: the Td gate's delivery/ANC-episode
 * detection falls back to matching by name when a site has not configured the
 * corresponding encounter-type/form UUID, and must not silently lose that match
 * just because this URL is shared.
 */
export function sequenceHistoryUrls(patientUuid: string, fhirBaseUrl: string, restBaseUrl: string) {
  const patient = patientUuid.trim();
  if (!patient) throw new Error('Missing patient');
  const encoded = encodeURIComponent(patient);
  const obs = 'uuid,voided,concept:(uuid),value';
  const rep = `custom:(uuid,voided,patient:(uuid),encounterDatetime,encounterType:(uuid,display),` +
    `form:(uuid,name,display),obs:(${obs},groupMembers:(${obs})))`;
  return {
    patient,
    fhirUrl: `${fhirBaseUrl}/Immunization?patient=${encoded}`,
    encounterUrl: `${restBaseUrl}/encounter?patient=${encoded}&v=${rep}&limit=100`,
  };
}
