import React from 'react';
import { render, screen, within } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { openmrsFetch } from '@openmrs/esm-framework';
import { IMAGING_PRIVILEGE } from '../privileges';
import routes from '../routes.json';
import OpenImagingList, { type OpenImaging, openImagingUrl } from './open-imaging.component';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback: string) => fallback;
  return { useTranslation: () => ({ t }) };
});

const row = (part: Partial<OpenImaging> = {}): OpenImaging => ({
  uuid: 'r1', patientUuid: 'pat-1', name: 'Test Client One', identifier: 'TEST-001', deceased: false, requestedAt: '2026-12-01T08:00:00Z',
  status: 'REQUESTED', urgency: 'EMERGENCY', examination: { display: 'X-ray: wrist' }, xray: true, side: { display: 'Left side' },
  pregnancy: { display: 'Possibly pregnant' }, ...part,
});

const show = () =>
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>
      <OpenImagingList />
    </SWRConfig>,
  );

describe('open imaging requests', () => {
  beforeEach(() => mockOpenmrsFetch.mockReset());

  it('shows every request in the order of the server, with a link to the Imaging page of the chart', async () => {
    const many = Array.from({ length: 120 }, (_, i) => row({ uuid: `m${i}`, urgency: 'ROUTINE', status: 'DONE', xray: false, pregnancy: null, side: null }));
    mockOpenmrsFetch.mockResolvedValue({ data: { available: true, results: [row(), ...many] } });
    show();
    const links = await screen.findAllByRole('link', { name: 'Test Client One' });
    expect(links).toHaveLength(121);
    expect(links[0]).toHaveAttribute('href', '/openmrs/spa/patient/pat-1/chart/imaging');
    expect(mockOpenmrsFetch.mock.calls[0][0]).toBe(openImagingUrl);
    const [, first, second] = screen.getAllByRole('row');
    for (const text of ['TEST-001', 'Emergency', 'X-ray: wrist, Left side', 'Possibly pregnant', 'Examination']) {
      expect(within(first).getByText(text)).toBeInTheDocument();
    }
    expect(within(second).getByText('Report')).toBeInTheDocument();
  });

  it('says when pregnancy was not asked, and shows a hidden request without what it is', async () => {
    mockOpenmrsFetch.mockResolvedValue({
      data: { available: true, results: [row({ pregnancy: null }), row({ uuid: 'r2', hidden: true, examination: undefined, xray: undefined, side: undefined, pregnancy: undefined })] },
    });
    show();
    expect(await screen.findByText('Not asked')).toBeInTheDocument();
    expect(screen.getAllByText('Hidden: sensitive')).toHaveLength(2);
  });

  it.each([
    [403, 'You do not have permission to see imaging requests'],
    [500, /Requests can be missing here/],
  ])('explains a %s and never calls the list empty', async (status, text) => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('failed'), { response: { status } }));
    show();
    expect(await screen.findByText(text)).toBeInTheDocument();
    expect(screen.queryByText('No imaging request is open')).not.toBeInTheDocument();
  });

  it('says when nothing is open, and at central that facilities keep the list', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { available: true, results: [] } });
    const { unmount } = show();
    expect(await screen.findByText('No imaging request is open')).toBeInTheDocument();
    unmount();
    mockOpenmrsFetch.mockResolvedValue({ data: { available: false } });
    show();
    expect(await screen.findByText('Each facility keeps its own list of imaging requests')).toBeInTheDocument();
  });

  it('registers the link and the dashboard behind the privilege of whoever examines', () => {
    const [link, dashboard] = ['open-imaging-dashboard-link', 'open-imaging-dashboard'].map((name) => routes.extensions.find((one) => one.name === name));
    expect(IMAGING_PRIVILEGE).toBe('Report Imaging');
    expect([link.privileges, dashboard.privileges]).toEqual([[IMAGING_PRIVILEGE], [IMAGING_PRIVILEGE]]);
    expect(dashboard.slot).toBe(link.meta.slot);
    // A lower number would change where a role lands.
    expect((link as { order: number }).order).toBeGreaterThan(2);
  });
});
