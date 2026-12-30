import React from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { openmrsFetch, useSession, userHasAccess } from '@openmrs/esm-framework';
import { createHomeDashboardLink } from '../home-dashboard/home-dashboard-link.component';
import { OPEN_REFERRALS_DASHBOARD, REFERRAL_PRIVILEGE } from '../privileges';
import routes from '../routes.json';
import OpenReferrals from './open-referrals.component';
import type { OpenReferral } from './open-referrals.resource';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback: string) => fallback;
  return { useTranslation: () => ({ t }) };
});

const referral = (overrides: Partial<OpenReferral> = {}): OpenReferral => ({
  encounterUuid: 'enc-1',
  patientUuid: 'pat-1',
  name: 'Test Client One',
  identifier: 'TEST-001',
  deceased: false,
  referralDate: '2026-12-01',
  daysOpen: 29,
  urgency: 'ROUTINE',
  destination: 'Test Hospital',
  ...overrides,
});

const answer = (results: Array<OpenReferral>, totalCount = results.length) =>
  mockOpenmrsFetch.mockResolvedValue({ data: { available: true, totalCount, results } });

const show = () =>
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>
      <OpenReferrals />
    </SWRConfig>,
  );

const lastQuery = () => new URLSearchParams(String(mockOpenmrsFetch.mock.calls.at(-1)[0]).split('?')[1]);

describe('open referrals', () => {
  beforeEach(() => mockOpenmrsFetch.mockReset());

  it('shows each referral with a link to the chart, a client with two of them twice', async () => {
    answer([
      referral(),
      referral({ encounterUuid: 'enc-2', referralDate: '2026-12-20', daysOpen: 10, urgency: 'EMERGENCY', destination: 'Second Hospital' }),
    ]);
    show();
    const links = await screen.findAllByRole('link', { name: 'Test Client One' });
    expect(links).toHaveLength(2);
    expect(links[0]).toHaveAttribute('href', '/openmrs/spa/patient/pat-1/chart/visits');
    const [, first, second] = screen.getAllByRole('row');
    for (const text of ['TEST-001', 'Routine', 'Test Hospital', '29', /2026/]) {
      expect(within(first).getByText(text)).toBeInTheDocument();
    }
    expect(within(second).getByText('Emergency')).toBeInTheDocument();
    expect(within(second).getByText('Second Hospital')).toBeInTheDocument();
  });

  it('marks a client who has died and leaves a missing answer blank', async () => {
    answer([referral({ deceased: true, urgency: null, destination: null, identifier: null })]);
    show();
    expect(await screen.findByText('Deceased')).toBeInTheDocument();
    expect(screen.getAllByText('-')).toHaveLength(3);
  });

  it('asks the server for the longest open first, then for the order chosen', async () => {
    answer([referral()]);
    show();
    await screen.findByText('Test Client One');
    expect(Object.fromEntries(lastQuery())).toEqual({ sort: 'daysOpen', direction: 'desc', startIndex: '0', limit: '20' });
    fireEvent.click(screen.getByRole('button', { name: /Days open/ }));
    await waitFor(() => expect(lastQuery().get('direction')).toBe('asc'));
    fireEvent.click(screen.getByRole('button', { name: /Urgency/ }));
    await waitFor(() => expect(lastQuery().get('sort')).toBe('urgency'));
    expect(lastQuery().get('direction')).toBe('desc');
  });

  it('pages on the server and returns to the last page when referrals have been closed', async () => {
    answer([referral()], 45);
    show();
    await screen.findByText('Test Client One');
    fireEvent.click(screen.getByRole('button', { name: /next page/i }));
    await waitFor(() => expect(lastQuery().get('startIndex')).toBe('20'));
    mockOpenmrsFetch.mockImplementation((url: string) =>
      Promise.resolve({
        data: { available: true, totalCount: 5, results: url.includes('startIndex=0') ? [referral({ name: 'Still Open' })] : [] },
      }),
    );
    fireEvent.click(screen.getByRole('button', { name: /next page/i }));
    expect(await screen.findByText('Still Open')).toBeInTheDocument();
    expect(lastQuery().get('startIndex')).toBe('0');
  });

  it('says when nothing is open', async () => {
    answer([]);
    show();
    expect(await screen.findByText('There are no open referrals')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('says at central that facilities keep the list', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { available: false } });
    show();
    expect(await screen.findByText('Each facility keeps its own list of open referrals')).toBeInTheDocument();
  });

  it.each([
    [403, 'You do not have permission to see referrals'],
    [503, 'This server does not know which facility it is. Contact ICT.'],
    [500, 'Reload the page. If it fails again, contact ICT.'],
  ])('explains a %s', async (status, text) => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('failed'), { response: { status } }));
    show();
    expect(await screen.findByText(text)).toBeInTheDocument();
  });
});

describe('open referrals home dashboard', () => {
  const extension = (name: string) => routes.extensions.find((candidate) => candidate.name === name);

  it('registers the link and its dashboard behind the same privilege, after the stock dashboards that set an order', () => {
    const link = extension('open-referrals-dashboard-link');
    const dashboard = extension('open-referrals-dashboard');
    expect(link).toMatchObject({ slot: 'homepage-dashboard-slot', meta: { name: 'open-referrals' } });
    // Service queues is 1 and appointments 2. A lower number here would change where a role lands.
    expect((link as { order: number }).order).toBeGreaterThan(2);
    expect(dashboard.slot).toBe(link.meta.slot);
    expect(link.privileges).toEqual([REFERRAL_PRIVILEGE]);
    expect(dashboard.privileges).toEqual([REFERRAL_PRIVILEGE]);
  });

  it('shows the link to a holder of the privilege only', () => {
    const DashboardLink = createHomeDashboardLink({
      name: OPEN_REFERRALS_DASHBOARD,
      titleKey: 'openReferrals',
      title: 'Open referrals',
      privilege: REFERRAL_PRIVILEGE,
    });
    (useSession as jest.Mock).mockReturnValue({ authenticated: true, user: { uuid: 'u', privileges: [], roles: [] } });
    (userHasAccess as jest.Mock).mockImplementation((privilege: string) => privilege === REFERRAL_PRIVILEGE);
    const { unmount } = render(<DashboardLink />);
    expect(screen.getByRole('link', { name: 'Open referrals' })).toHaveAttribute('href', '/openmrs/spa/home/open-referrals');
    unmount();
    (userHasAccess as jest.Mock).mockReturnValue(false);
    expect(render(<DashboardLink />).container).toBeEmptyDOMElement();
  });
});
