import React from 'react';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { launchWorkspace2, openmrsFetch, useSession, userHasAccess } from '@openmrs/esm-framework';
import { createHomeDashboardLink } from '../home-dashboard/home-dashboard-link.component';
import { ANTENATAL_PRIVILEGE, OVERDUE_ANTENATAL_DASHBOARD } from '../privileges';
import routes from '../routes.json';
import OverdueAntenatal, { ATTEMPT_WORKSPACE } from './overdue-antenatal.component';
import type { OverdueAntenatalPage, OverdueWoman } from './overdue-antenatal.resource';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;
const mockLaunch = launchWorkspace2 as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback: string, values: Record<string, unknown> = {}) =>
    fallback.replace(/{{(\w+)}}/g, (_match, name) => String(values[name]));
  return { useTranslation: () => ({ t }) };
});

const woman = (overrides: Partial<OverdueWoman> = {}): OverdueWoman => ({
  patientUuid: 'pat-1',
  name: 'Test Client One',
  identifier: 'TEST-001',
  phone: '0000000001',
  dueDate: '2026-12-01',
  daysOverdue: 29,
  lastContactDate: '2026-11-03',
  attempts: 0,
  lastAttempt: null,
  ...overrides,
});

const attemptForm = { uuid: 'form-uuid', name: 'Antenatal Follow-up Attempt' };

const answer = (results: Array<OverdueWoman>, more: Partial<OverdueAntenatalPage> = {}) =>
  mockOpenmrsFetch.mockResolvedValue({
    data: { available: true, totalCount: results.length, withoutDate: 0, attemptForm, results, ...more },
  });

const show = () =>
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>
      <OverdueAntenatal />
    </SWRConfig>,
  );

const lastQuery = () => new URLSearchParams(String(mockOpenmrsFetch.mock.calls.at(-1)[0]).split('?')[1]);

describe('overdue antenatal contacts', () => {
  beforeEach(() => {
    mockOpenmrsFetch.mockReset();
    mockLaunch.mockReset();
  });

  it('shows each woman with a link to the chart and her last follow-up attempt', async () => {
    answer([
      woman({
        attempts: 2,
        lastAttempt: { date: '2026-12-20', method: 'PHONE', reached: false, result: 'HANDED_OVER' },
      }),
      woman({ patientUuid: 'pat-2', name: 'Test Client Two', phone: null, identifier: null }),
    ]);
    show();
    expect(await screen.findByRole('link', { name: 'Test Client One' })).toHaveAttribute(
      'href',
      '/openmrs/spa/patient/pat-1/chart/visits',
    );
    const [, first, second] = screen.getAllByRole('row');
    for (const text of ['TEST-001', '0000000001', '29', /phone call, not reached/, 'Handed over to the CHW', /2 attempts/]) {
      expect(within(first).getByText(text)).toBeInTheDocument();
    }
    expect(within(second).getAllByText('-')).toHaveLength(1);
    expect(within(second).getByText('None')).toBeInTheDocument();
  });

  it('opens the attempt form for her without a visit, and loads the list again once it is saved', async () => {
    answer([woman()]);
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Record attempt for Test Client One' }));
    const [name, workspace, window] = mockLaunch.mock.calls[0];
    expect(name).toBe(ATTEMPT_WORKSPACE);
    expect(workspace).toMatchObject({
      form: { uuid: 'form-uuid', display: 'Antenatal Follow-up Attempt: Test Client One' },
      encounterUuid: '',
    });
    expect(window).toMatchObject({ patientUuid: 'pat-1', visitContext: null });
    const calls = mockOpenmrsFetch.mock.calls.length;
    answer([]);
    workspace.handlePostResponse();
    expect(await screen.findByText('No antenatal contact is overdue')).toBeInTheDocument();
    expect(mockOpenmrsFetch.mock.calls.length).toBeGreaterThan(calls);
  });

  it('offers no attempt where the server does not have the form', async () => {
    answer([woman()], { attemptForm: null });
    show();
    await screen.findByText('Test Client One');
    expect(screen.queryByRole('button', { name: /Record attempt/ })).not.toBeInTheDocument();
  });

  it('asks the server for the longest overdue first, then for the other order', async () => {
    answer([woman()]);
    show();
    await screen.findByText('Test Client One');
    expect(Object.fromEntries(lastQuery())).toEqual({ direction: 'desc', startIndex: '0', limit: '20' });
    fireEvent.click(screen.getByRole('button', { name: /Days overdue/ }));
    await waitFor(() => expect(lastQuery().get('direction')).toBe('asc'));
  });

  it('pages on the server and returns to the last page when women have left the list', async () => {
    answer([woman()], { totalCount: 45 });
    show();
    await screen.findByText('Test Client One');
    fireEvent.click(screen.getByRole('button', { name: /next page/i }));
    await waitFor(() => expect(lastQuery().get('startIndex')).toBe('20'));
    mockOpenmrsFetch.mockImplementation((url: string) =>
      Promise.resolve({
        data: {
          available: true,
          totalCount: 5,
          attemptForm,
          results: url.includes('startIndex=0') ? [woman({ name: 'Still Overdue' })] : [],
        },
      }),
    );
    fireEvent.click(screen.getByRole('button', { name: /next page/i }));
    expect(await screen.findByText('Still Overdue')).toBeInTheDocument();
    expect(lastQuery().get('startIndex')).toBe('0');
  });

  it('says how many women have no return date, also when nobody is overdue', async () => {
    answer([], { withoutDate: 3 });
    show();
    expect(await screen.findByText('No antenatal contact is overdue')).toBeInTheDocument();
    expect(screen.getByText('Pregnant women with no return date recorded: 3')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('says at central that facilities keep the list', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { available: false } });
    show();
    expect(
      await screen.findByText('Each facility keeps its own list of overdue antenatal contacts'),
    ).toBeInTheDocument();
  });

  it.each([
    [403, 'You do not have permission to see antenatal records'],
    [503, 'This server does not know which facility it is. Contact ICT.'],
    [500, 'Reload the page. If it fails again, contact ICT.'],
  ])('explains a %s', async (status, text) => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('failed'), { response: { status } }));
    show();
    expect(await screen.findByText(text)).toBeInTheDocument();
  });
});

describe('overdue antenatal home dashboard', () => {
  const extension = (name: string) => routes.extensions.find((candidate) => candidate.name === name);

  it('registers the link and its dashboard behind the same privilege, after the open referrals', () => {
    const link = extension('overdue-antenatal-dashboard-link');
    const dashboard = extension('overdue-antenatal-dashboard');
    expect(link).toMatchObject({ slot: 'homepage-dashboard-slot', meta: { name: 'overdue-antenatal' } });
    expect((link as { order: number }).order).toBeGreaterThan(
      (extension('open-referrals-dashboard-link') as { order: number }).order,
    );
    expect(dashboard.slot).toBe(link.meta.slot);
    expect(link.privileges).toEqual([ANTENATAL_PRIVILEGE]);
    expect(dashboard.privileges).toEqual([ANTENATAL_PRIVILEGE]);
  });

  it('registers the form for use outside the chart in a window that closes with the page', () => {
    const workspace = routes.workspaces2.find((candidate) => candidate.name === ATTEMPT_WORKSPACE);
    expect(workspace.component).toBe('@openmrs/esm-patient-forms-app#exportedPatientFormEntryWorkspace');
    const window = routes.workspaceWindows2.find((candidate) => candidate.name === workspace.window);
    const group = routes.workspaceGroups2.find((candidate) => candidate.name === window.group);
    expect('/openmrs/spa/home/overdue-antenatal').toMatch(new RegExp(group.scopePattern));
    expect('/openmrs/spa/home/open-referrals').not.toMatch(new RegExp(group.scopePattern));
  });

  it('shows the link to a holder of the privilege only', () => {
    const DashboardLink = createHomeDashboardLink({
      name: OVERDUE_ANTENATAL_DASHBOARD,
      titleKey: 'overdueAntenatal',
      title: 'Overdue antenatal contacts',
      privilege: ANTENATAL_PRIVILEGE,
    });
    (useSession as jest.Mock).mockReturnValue({ authenticated: true, user: { uuid: 'u', privileges: [], roles: [] } });
    (userHasAccess as jest.Mock).mockImplementation((privilege: string) => privilege === ANTENATAL_PRIVILEGE);
    const { unmount } = render(<DashboardLink />);
    expect(screen.getByRole('link', { name: 'Overdue antenatal contacts' })).toHaveAttribute(
      'href',
      '/openmrs/spa/home/overdue-antenatal',
    );
    unmount();
    (userHasAccess as jest.Mock).mockReturnValue(false);
    expect(render(<DashboardLink />).container).toBeEmptyDOMElement();
  });
});
