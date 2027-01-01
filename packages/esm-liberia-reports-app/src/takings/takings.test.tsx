import React from 'react';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { openmrsFetch, showModal, showSnackbar, useSession, userHasAccess } from '@openmrs/esm-framework';
import { createHomeDashboardLink } from '../home-dashboard/home-dashboard-link.component';
import { TAKINGS_DASHBOARD, TAKINGS_PRIVILEGES } from '../privileges';
import routes from '../routes.json';
import CancelPaymentModal from './cancel-payment.modal';
import EndOfDayTakings from './takings.component';
import type { Payment, Takings } from './takings.resource';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;
const mockUseSession = useSession as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback: string, values: Record<string, unknown> = {}) =>
    fallback.replace(/{{(\w+)}}/g, (_match, name) => String(values[name]));
  return { useTranslation: () => ({ t }) };
});

const payment = (overrides: Partial<Payment> = {}): Payment => ({
  uuid: 'payment-1',
  bill: 'bill-1',
  receiptNumber: 'R-1',
  time: '2026-12-30 08:15',
  cashPoint: 'Test Cash Point',
  cashierUuid: 'mary',
  cashier: 'Mary Test (mary)',
  amount: 100,
  mode: 'Cash',
  reference: null,
  billAdjusted: false,
  ...overrides,
});

const takings = (overrides: Partial<Takings> = {}): Takings => ({
  available: true,
  date: '2026-12-30',
  today: '2026-12-30',
  readAt: '2026-12-30 17:05',
  scope: 'own',
  mayCancel: false,
  facility: 'Test Facility',
  currency: 'LRD',
  cashier: 'mary',
  cashiers: [{ uuid: 'mary', name: 'Mary Test (mary)' }],
  total: { count: 2, amount: 1250.5 },
  groups: [
    { cashPoint: 'Test Cash Point', cashierUuid: 'mary', cashier: 'Mary Test (mary)', mode: 'Cash', count: 1, amount: 100 },
    { cashPoint: 'Test Cash Point', cashierUuid: 'mary', cashier: 'Mary Test (mary)', mode: 'Mobile Money', count: 1, amount: 1150.5 },
  ],
  byMode: [
    { mode: 'Cash', count: 1, amount: 100 },
    { mode: 'Mobile Money', count: 1, amount: 1150.5 },
  ],
  byCashier: [{ cashierUuid: 'mary', cashier: 'Mary Test (mary)', count: 2, amount: 1250.5 }],
  payments: [payment(), payment({ receiptNumber: 'R-2', time: '2026-12-30 09:40', mode: 'Mobile Money', amount: 1150.5, reference: 'Reference: TEST-1' })],
  voidedTotal: { count: 0, amount: 0 },
  voided: [],
  refundedTotal: { count: 0, amount: 0 },
  refunds: [],
  ...overrides,
});

const everyone = (overrides: Partial<Takings> = {}) =>
  takings({
    scope: 'all',
    cashier: null,
    cashiers: [{ uuid: 'john', name: 'John Test (john)' }, { uuid: 'mary', name: 'Mary Test (mary)' }],
    byCashier: [
      { cashierUuid: 'john', cashier: 'John Test (john)', count: 1, amount: 100 },
      { cashierUuid: 'mary', cashier: 'Mary Test (mary)', count: 1, amount: 1150.5 },
    ],
    ...overrides,
  });

const empty: Partial<Takings> = { total: { count: 0, amount: 0 }, groups: [], byMode: [], byCashier: [], payments: [] };

const answer = (data: unknown) => mockOpenmrsFetch.mockResolvedValue({ data });
const show = () =>
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>
      <EndOfDayTakings />
    </SWRConfig>,
  );
const lastUrl = () => String(mockOpenmrsFetch.mock.calls.at(-1)[0]);

describe('end of day takings', () => {
  beforeEach(() => {
    mockOpenmrsFetch.mockReset();
    mockUseSession.mockReturnValue({ authenticated: true, user: { uuid: 'mary', privileges: [], roles: [] } });
  });

  it('shows a cashier their own day, as the server adds it up', async () => {
    answer(takings());
    show();
    expect(await screen.findByTestId('grand-total')).toHaveTextContent('Total taken: LRD 1,250.50');
    expect(lastUrl()).toBe('/ws/rest/v1/liberiaemr/takings');
    const modes = screen.getByRole('table', { name: 'By payment mode' });
    expect(within(modes).getByRole('row', { name: 'Cash 1 100.00' })).toBeInTheDocument();
    expect(within(modes).getByRole('row', { name: 'Total 2 1,250.50' })).toBeInTheDocument();
    const list = screen.getByRole('table', { name: 'List of payments' });
    expect(within(list).getByRole('row', { name: 'R-2 09:40 Mary Test (mary) Mobile Money Reference: TEST-1 1,150.50' })).toBeInTheDocument();
    expect(screen.queryByLabelText('Cashier')).not.toBeInTheDocument();
    expect(screen.queryByRole('table', { name: 'By cashier' })).not.toBeInTheDocument();
  });

  it('lets a supervisor choose one cashier, and links the file for the same choice', async () => {
    answer(everyone());
    show();
    expect(await screen.findByRole('table', { name: 'By cashier' })).toBeInTheDocument();
    answer(everyone({ cashier: 'john' }));
    fireEvent.change(screen.getByLabelText('Cashier'), { target: { value: 'john' } });
    await waitFor(() => expect(lastUrl()).toBe('/ws/rest/v1/liberiaemr/takings?cashier=john'));
    expect(await screen.findByRole('link', { name: 'Download CSV' })).toHaveAttribute(
      'href',
      '/openmrs/ws/rest/v1/liberiaemr/takings/export?date=2026-12-30&cashier=john',
    );
  });

  it('takes today from the server, and asks for an earlier day', async () => {
    answer(takings());
    show();
    const date = await screen.findByLabelText('Date');
    await waitFor(() => expect(date).toHaveValue('2026-12-30'));
    expect(date).toHaveAttribute('max', '2026-12-30');
    fireEvent.change(date, { target: { value: '2026-12-29' } });
    await waitFor(() => expect(lastUrl()).toBe('/ws/rest/v1/liberiaemr/takings?date=2026-12-29'));
  });

  it('says that nothing was recorded, and not a total of zero', async () => {
    answer(takings(empty));
    show();
    expect(await screen.findByTestId('no-payments')).toHaveTextContent('No payments were recorded on this day');
    expect(screen.queryByTestId('grand-total')).not.toBeInTheDocument();
  });

  it('shows no figure, print or file when the load fails', async () => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('500'), { response: { status: 500 } }));
    show();
    expect(await screen.findByText('The takings could not be loaded')).toBeInTheDocument();
    for (const id of ['grand-total', 'no-payments']) {
      expect(screen.queryByTestId(id)).not.toBeInTheDocument();
    }
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Print' })).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Download CSV' })).not.toBeInTheDocument();
  });

  it('takes the figures away when a refresh fails or another day is loading', async () => {
    answer(takings());
    show();
    await screen.findByTestId('grand-total');
    mockOpenmrsFetch.mockRejectedValue(new Error('offline'));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    expect(await screen.findByText('The takings could not be loaded')).toBeInTheDocument();
    expect(screen.queryByTestId('grand-total')).not.toBeInTheDocument();
    mockOpenmrsFetch.mockReturnValue(new Promise(() => {}));
    fireEvent.change(screen.getByLabelText('Date'), { target: { value: '2026-12-29' } });
    expect(await screen.findByText('Loading the takings...')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  it('says when the user may not see them', async () => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('403'), { response: { status: 403 } }));
    show();
    expect(await screen.findByText('You do not have permission to see these takings')).toBeInTheDocument();
  });

  it('says at central that each facility keeps its own', async () => {
    answer({ available: false });
    show();
    expect(await screen.findByText('Each facility keeps its own takings')).toBeInTheDocument();
  });

  it('lists voided payments and refunds apart from the total', async () => {
    answer(
      takings({
        voidedTotal: { count: 1, amount: 70 },
        voided: [payment({ receiptNumber: 'R-8', amount: 70, voidedAt: '2026-12-31 09:00', voidedBy: 'Head Test (head)', voidReason: 'Entered twice' })],
        refundedTotal: { count: 1, amount: 15 },
        refunds: [payment({ receiptNumber: 'R-9', amount: 15 })],
      }),
    );
    show();
    const voided = await screen.findByRole('table', { name: 'Voided payments, not counted above' });
    expect(within(voided).getByRole('row', { name: 'R-8 08:15 2026-12-31 09:00 Head Test (head) Entered twice Mary Test (mary) Cash 70.00' })).toBeInTheDocument();
    const refunds = screen.getByRole('table', { name: 'Refunds paid out, not taken off the total' });
    expect(within(refunds).getByRole('row', { name: 'R-9 08:15 Mary Test (mary) 15.00' })).toBeInTheDocument();
    expect(screen.getByTestId('grand-total')).toHaveTextContent('1,250.50');
  });

  it('prints the report alone, with room for the count and the signatures', async () => {
    answer(takings({ mayCancel: true }));
    show();
    await screen.findByTestId('grand-total');
    expect(screen.getByText(/Cash counted/)).not.toBeVisible();
    let printed: Document;
    const append = document.body.appendChild.bind(document.body);
    jest.spyOn(document.body, 'appendChild').mockImplementation((node: Node) => {
      const added = append(node);
      if (node instanceof HTMLIFrameElement) {
        printed = node.contentDocument;
        node.contentWindow.print = jest.fn();
        node.contentWindow.focus = jest.fn();
      }
      return added;
    });
    fireEvent.click(screen.getByRole('button', { name: 'Print' }));
    expect(printed.title).toBe('Takings of 2026-12-30');
    expect(printed.body).toHaveTextContent('Test Facility');
    expect(printed.body).toHaveTextContent('1,250.50');
    expect(within(printed.body).getByText(/Cash counted/)).toBeVisible();
    expect(printed.body).toHaveTextContent('Supervisor, name and signature');
    expect(printed.body).not.toHaveTextContent('Cancel payment');
    expect(printed.body).not.toHaveTextContent('Actions');
    expect(printed.defaultView.print).toHaveBeenCalled();
    (document.body.appendChild as unknown as jest.SpyInstance).mockRestore();
  });

  it('offers to cancel a payment only to a user who may, and reads the day again afterwards', async () => {
    answer(takings());
    const { unmount } = show();
    await screen.findByTestId('grand-total');
    expect(screen.queryByRole('button', { name: /Cancel payment/ })).not.toBeInTheDocument();
    unmount();
    answer(everyone({ mayCancel: true }));
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel payment R-2 of 09:40' }));
    const [name, props] = (showModal as jest.Mock).mock.calls.at(-1);
    expect(routes.modals.map((modal) => modal.name)).toContain(name);
    expect(props).toMatchObject({ amount: 'LRD 1,150.50', payment: { receiptNumber: 'R-2' } });
    const before = mockOpenmrsFetch.mock.calls.length;
    act(() => {
      props.onCancelled();
    });
    await waitFor(() => expect(mockOpenmrsFetch.mock.calls.length).toBe(before + 1));
  });

  it('cancels with a reason, and says when the server refuses', async () => {
    const closeModal = jest.fn();
    const onCancelled = jest.fn();
    render(<CancelPaymentModal payment={payment()} amount="LRD 100.00" closeModal={closeModal} onCancelled={onCancelled} />);
    const button = screen.getByRole('button', { name: 'Cancel payment' });
    const reason = screen.getByLabelText('Reason');
    expect(button).toBeDisabled();
    fireEvent.change(reason, { target: { value: '   ' } });
    expect(button).toBeDisabled();
    fireEvent.change(reason, { target: { value: ' Entered twice & wrong ' } });
    mockOpenmrsFetch.mockRejectedValueOnce(
      Object.assign(new Error('403'), { responseBody: { error: { message: 'Privilege required' } } }),
    );
    fireEvent.click(button);
    expect(await screen.findByText('Privilege required')).toBeInTheDocument();
    expect(closeModal).not.toHaveBeenCalled();
    expect(onCancelled).not.toHaveBeenCalled();
    mockOpenmrsFetch.mockResolvedValueOnce({ status: 204 });
    fireEvent.click(button);
    await waitFor(() => expect(onCancelled).toHaveBeenCalledTimes(1));
    expect(mockOpenmrsFetch).toHaveBeenLastCalledWith(
      '/ws/rest/v1/billing/bill/bill-1/payment/payment-1?reason=Entered+twice+%26+wrong',
      { method: 'DELETE' },
    );
    expect(closeModal).toHaveBeenCalledTimes(1);
    expect(showSnackbar).toHaveBeenCalledWith({ kind: 'success', title: 'Payment cancelled' });
  });

  it('does not show the last user\'s figures to the next one', async () => {
    const cache = new Map();
    const page = () => (
      <SWRConfig value={{ provider: () => cache, dedupingInterval: 0, shouldRetryOnError: false }}>
        <EndOfDayTakings />
      </SWRConfig>
    );
    answer(takings());
    const { unmount } = render(page());
    await screen.findByTestId('grand-total');
    unmount();
    mockUseSession.mockReturnValue({ authenticated: true, user: { uuid: 'john', privileges: [], roles: [] } });
    mockOpenmrsFetch.mockReturnValue(new Promise(() => {}));
    render(page());
    expect(screen.queryByTestId('grand-total')).not.toBeInTheDocument();
  });

  it('links those who hold either privilege, in the menu and in routes.json', () => {
    const link = routes.extensions.find(({ name }) => name === 'takings-dashboard-link');
    const dashboard = routes.extensions.find(({ name }) => name === 'takings-dashboard');
    expect(dashboard.slot).toBe(link.meta.slot);
    expect(dashboard.displayExpression).toBe(link.displayExpression);
    const shown = (...held: Array<string>) =>
      new Function('session', `return ${link.displayExpression}`)({
        user: { roles: [], privileges: held.map((display) => ({ display })) },
      });
    const Link = createHomeDashboardLink({ name: TAKINGS_DASHBOARD, titleKey: 'x', title: 'End of day takings', privilege: TAKINGS_PRIVILEGES });
    for (const [held, expected] of [
      ['Manage Cashier Bills', true],
      ['View All Cashier Takings', true],
      ['View Cashier Bills', false],
    ] as const) {
      expect(shown(held)).toBe(expected);
      (userHasAccess as jest.Mock).mockImplementation((privilege: string) => privilege === held);
      const { unmount } = render(<Link />);
      expect(Boolean(screen.queryByRole('link', { name: 'End of day takings' }))).toBe(expected);
      unmount();
    }
    expect(new Function('session', `return ${link.displayExpression}`)({ user: null })).toBe(false);
  });
});
