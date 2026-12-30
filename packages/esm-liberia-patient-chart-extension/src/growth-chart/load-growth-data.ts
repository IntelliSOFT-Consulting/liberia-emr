import { holdsHiddenValue } from '../sensitive-values/sensitive-values.ts';

type Bundle = {
  resourceType?: string;
  entry?: Array<{ resource?: { id?: string; resourceType?: string } }>;
  link?: Array<{ relation: string; url: string }>;
};

/** Path from the API root ("/ws/..."), dropping the server's host and context path. */
function fromApiRoot(href: string): string {
  const url = new URL(href, 'http://openmrs.local');
  const at = url.pathname.indexOf('/ws/fhir2/');
  if (at < 0) throw new Error('Unexpected link to the next page of observations');
  return `${url.pathname.slice(at)}${url.search}`;
}

export function observationUrl(fhirBaseUrl: string, patientUuid: string, conceptUuids: string[]): string {
  const codes = [...new Set(conceptUuids.filter(Boolean))].map(encodeURIComponent).join(',');
  return `${fhirBaseUrl}/Observation?subject:Patient=${encodeURIComponent(patientUuid)}&code=${codes}` +
    '&_summary=data&_sort=-date&_count=100';
}

/**
 * Every page, or an error. A child with a daily weight has more than one page, and a chart that
 * silently leaves out some measurements would show a wrong picture of the growth. The bundle's total
 * is not compared: the server counts it again on each page for what this user may read.
 */
export async function loadObservations(firstUrl: string, fetchPage: (url: string) => Promise<Bundle>) {
  const found = new Map<string, object>();
  const seen = new Set<string>();
  let unnamed = 0;
  let url: string | undefined = firstUrl;
  while (url) {
    if (seen.has(url)) throw new Error('Repeated page of observations');
    seen.add(url);
    const page: Bundle = await fetchPage(url);
    // A hidden measurement must not look like one that was never taken.
    if (holdsHiddenValue(page)) throw new Error('The measurements hold hidden sensitive values');
    if (page?.resourceType !== 'Bundle') throw new Error('Unexpected answer to the observation search');
    for (const { resource } of page.entry ?? []) {
      if (resource?.resourceType === 'Observation') found.set(resource.id ?? `unnamed-${unnamed++}`, resource);
    }
    const next = page.link?.find((link) => link.relation === 'next')?.url;
    url = next ? fromApiRoot(next) : undefined;
  }
  return [...found.values()];
}
