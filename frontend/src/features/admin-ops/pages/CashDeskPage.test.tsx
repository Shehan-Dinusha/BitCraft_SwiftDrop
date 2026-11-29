import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useAuthStore } from '@/store/useAuthStore';
import {
  cashApi,
  type CashDeskResponse,
  type CashHandoverResponse,
  type CashOverviewResponse
} from '@/services/api/cashApi';
import { CashDeskPage } from './CashDeskPage';

const handover: CashHandoverResponse = {
  handoverId: 'h1',
  courierId: 'c1',
  courierName: 'Nuwan Silva',
  district: 'COLOMBO',
  expectedAmount: 770,
  currency: 'LKR',
  status: 'SUBMITTED',
  submittedAt: '2026-11-22T10:00:00Z'
};

const desk: CashDeskResponse = {
  district: 'COLOMBO',
  currency: 'LKR',
  withCouriers: [],
  toCount: [handover],
  atHub: [],
  refunds: [],
  hubCash: 0,
  deposits: [
    {
      depositId: 'd1',
      district: 'COLOMBO',
      amount: 25400,
      currency: 'LKR',
      reference: 'BOC-884213',
      status: 'SUBMITTED',
      depositedAt: '2026-11-22T10:00:00Z'
    }
  ]
};

const openAs = (role: 'DISPATCHER' | 'SYSTEM_ADMIN', path = '/ops/cash') => {
  useAuthStore.setState({ user: { id: 'u1', role, district: 'COLOMBO' }, role: 'ADMIN_OPS' });
  return render(
    <MemoryRouter initialEntries={[path]}>
      <CashDeskPage />
    </MemoryRouter>
  );
};

describe('CashDeskPage', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(cashApi, 'desk').mockResolvedValue(desk);
  });

  it('saves a different count only with a note', async () => {
    const count = vi.spyOn(cashApi, 'count').mockResolvedValue(handover);
    openAs('DISPATCHER');
    fireEvent.click(await screen.findByRole('button', { name: 'Count' }));
    const dialog = within(await screen.findByRole('dialog'));
    const save = dialog.getByRole('button', { name: 'Save count' });
    expect(save).toBeDisabled();

    fireEvent.change(dialog.getByLabelText(/Amount counted/), { target: { value: '700' } });
    expect(dialog.getByText('Short by LKR 70.00')).toBeInTheDocument();
    expect(save).toBeDisabled();
    fireEvent.change(dialog.getByLabelText(/Why it differs/), { target: { value: '70 missing' } });
    fireEvent.click(save);

    await waitFor(() =>
      expect(count).toHaveBeenCalledWith('h1', { countedAmount: 700, note: '70 missing' })
    );
  });

  it('keeps the dialog open with the reason when the count is refused', async () => {
    vi.spyOn(cashApi, 'count').mockRejectedValue(new Error('This handover was already counted.'));
    openAs('DISPATCHER');
    fireEvent.click(await screen.findByRole('button', { name: 'Count' }));
    const dialog = within(await screen.findByRole('dialog'));
    fireEvent.change(dialog.getByLabelText(/Amount counted/), { target: { value: '770' } });
    fireEvent.click(dialog.getByRole('button', { name: 'Save count' }));

    expect(await dialog.findByRole('alert')).toHaveTextContent('already counted');
  });

  it('lets only an admin confirm a deposit, and an admin never counts or banks', async () => {
    const dispatcher = openAs('DISPATCHER', '/ops/cash?tab=deposits');
    expect(await screen.findByText('BOC-884213')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Confirm' })).not.toBeInTheDocument();
    dispatcher.unmount();

    const admin = openAs('SYSTEM_ADMIN', '/ops/cash?district=COLOMBO&tab=deposits');
    expect(await screen.findByRole('button', { name: 'Confirm' })).toBeInTheDocument();
    expect(cashApi.desk).toHaveBeenLastCalledWith('COLOMBO');
    admin.unmount();

    const count = openAs('SYSTEM_ADMIN', '/ops/cash?district=COLOMBO&tab=count');
    expect(await screen.findByText('Nuwan Silva')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /All districts/ })).toHaveAttribute(
      'href',
      '/ops/cash'
    );
    expect(screen.queryByRole('button', { name: 'Count' })).not.toBeInTheDocument();
    count.unmount();

    openAs('SYSTEM_ADMIN', '/ops/cash?district=COLOMBO&tab=hub');
    expect(await screen.findByText('Cash at the hub')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Deposit' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Refund a fee' })).not.toBeInTheDocument();
  });

  describe('admin overview', () => {
    const overview: CashOverviewResponse = {
      from: '2026-11-23',
      to: '2026-11-29',
      currency: 'LKR',
      toConfirm: [desk.deposits[0]!],
      districts: [
        {
          district: 'COLOMBO',
          withCouriers: 1000,
          toCount: 770,
          atHub: 500,
          toConfirm: 25400,
          banked: 48200,
          shortage: 70,
          oldestUnbankedAt: '2026-11-20T03:00:00Z'
        },
        {
          district: 'KANDY',
          withCouriers: 300,
          toCount: 0,
          atHub: 0,
          toConfirm: 0,
          banked: 0,
          shortage: 0,
          oldestUnbankedAt: new Date().toISOString()
        }
      ]
    };

    const openOverview = () => {
      useAuthStore.setState({ user: { id: 'u1', role: 'SYSTEM_ADMIN' }, role: 'ADMIN_OPS' });
      return render(
        <QueryClientProvider client={new QueryClient()}>
          <MemoryRouter initialEntries={['/ops/cash']}>
            <CashDeskPage />
          </MemoryRouter>
        </QueryClientProvider>
      );
    };

    it('shows totals and one row per district, never a courier, and links to each district', async () => {
      const load = vi.spyOn(cashApi, 'overview').mockResolvedValue(overview);
      openOverview();

      const districts = await screen.findByRole('table', { name: 'Cash per district' });
      expect(within(districts).getByText('Colombo')).toBeInTheDocument();
      expect(within(districts).getByText('Kandy')).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Open Colombo' })).toHaveAttribute(
        'href',
        '/ops/cash?district=COLOMBO'
      );
      // Colombo's cash has waited more than two days; Kandy's was collected just now.
      expect(within(districts).getByText(/days$/)).toHaveClass('text-status-warning-fg');
      expect(within(districts).getByText('Under 1 h')).not.toHaveClass('text-status-warning-fg');
      expect(screen.getByText('Couriers LKR 1,300.00 · hubs LKR 1,270.00')).toBeInTheDocument();
      expect(screen.queryByText('Nuwan Silva')).not.toBeInTheDocument();
      expect(cashApi.desk).not.toHaveBeenCalled();
      expect(load).toHaveBeenCalledWith(expect.any(String), expect.any(String));
    });

    it('confirms a deposit from the overview', async () => {
      vi.spyOn(cashApi, 'overview').mockResolvedValue(overview);
      const confirm = vi
        .spyOn(cashApi, 'confirmDeposit')
        .mockResolvedValue({ ...desk.deposits[0]!, status: 'CONFIRMED' });
      openOverview();

      const toConfirm = await screen.findByRole('table', { name: 'Deposits to confirm' });
      fireEvent.click(within(toConfirm).getByRole('button', { name: 'Confirm' }));
      const dialog = within(await screen.findByRole('dialog'));
      fireEvent.click(dialog.getByRole('button', { name: 'Confirm' }));

      await waitFor(() => expect(confirm).toHaveBeenCalledWith('d1'));
      expect(await screen.findByText('Deposit confirmed')).toBeInTheDocument();
    });
  });
});
