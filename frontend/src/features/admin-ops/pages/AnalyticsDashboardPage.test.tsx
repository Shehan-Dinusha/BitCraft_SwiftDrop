import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { analyticsAiApi } from '@/services/api/analyticsAiApi';
import { cashApi } from '@/services/api/cashApi';
import { useAuthStore } from '@/store/useAuthStore';
import { AnalyticsDashboardPage } from './AnalyticsDashboardPage';

describe('AnalyticsDashboardPage', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.stubGlobal(
      'ResizeObserver',
      class {
        observe() {}
        unobserve() {}
        disconnect() {}
      }
    );
    vi.spyOn(analyticsAiApi, 'getDailyDeliveries').mockResolvedValue({
      from: '2026-11-23',
      to: '2026-11-29',
      timezone: 'Asia/Colombo',
      days: [{ date: '2026-11-29', created: 60, delivered: 46, failed: 7 }]
    });
    vi.spyOn(analyticsAiApi, 'getSuccessRate').mockResolvedValue({
      from: '2026-11-23',
      to: '2026-11-29',
      timezone: 'Asia/Colombo',
      delivered: 46,
      failed: 7,
      completed: 53,
      successRatePercent: 86.79,
      failureRatePercent: 13.21
    });
    vi.spyOn(cashApi, 'report').mockRejectedValue(new Error('not in this test'));
    vi.spyOn(analyticsAiApi, 'getFailureReasons').mockResolvedValue({
      from: '2026-11-23',
      to: '2026-11-29',
      timezone: 'Asia/Colombo',
      failed: 7,
      causes: [{ cause: 'WRONG_ADDRESS', failed: 7 }]
    });
    vi.spyOn(analyticsAiApi, 'getDistrictResults').mockResolvedValue({
      from: '2026-11-23',
      to: '2026-11-29',
      timezone: 'Asia/Colombo',
      districts: [
        { district: 'GALLE', created: 12, delivered: 9, failed: 3, successRatePercent: 75 },
        { district: 'KANDY', created: 4, delivered: 0, failed: 0, successRatePercent: null }
      ]
    });
    vi.spyOn(analyticsAiApi, 'getCourierResults').mockResolvedValue({
      from: '2026-11-23',
      to: '2026-11-29',
      timezone: 'Asia/Colombo',
      district: 'COLOMBO',
      couriers: [
        {
          courierId: '5ffad75d-1226-48c4-abb8-0d4024e8c3d9',
          courierName: 'Nazeer Marikar',
          delivered: 11,
          failed: 1,
          successRatePercent: 91.67
        }
      ]
    });
  });

  const open = (role: 'DISPATCHER' | 'SYSTEM_ADMIN') => {
    useAuthStore.setState({
      user: { id: 'u1', role, district: role === 'DISPATCHER' ? 'COLOMBO' : undefined },
      role: 'ADMIN_OPS'
    });
    return render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <AnalyticsDashboardPage />
        </MemoryRouter>
      </QueryClientProvider>
    );
  };

  it.each(['DISPATCHER', 'SYSTEM_ADMIN'] as const)(
    'shows %s the period totals and no courier workload',
    async (role) => {
      open(role);

      expect(await screen.findByText('86.79%')).toBeInTheDocument();
      expect(screen.getByText('Deliveries that failed in the period')).toBeInTheDocument();
      expect(screen.getByText('Deliveries completed in the period')).toBeInTheDocument();
      expect(screen.queryByText(/Courier workload/)).not.toBeInTheDocument();
      expect(screen.queryByText(/courier IDs/)).not.toBeInTheDocument();
      expect(screen.queryByText('Success vs failure')).not.toBeInTheDocument();
      expect(screen.queryByText(/active orders/i)).not.toBeInTheDocument();
    }
  );

  it('shows the admin every district, never couriers, and narrows the page to a chosen one', async () => {
    open('SYSTEM_ADMIN');

    const table = await screen.findByRole('table', { name: 'Results per district' });
    expect(within(table).getByRole('row', { name: /Galle/ })).toHaveTextContent('75.0%');
    expect(within(table).getByRole('row', { name: /Kandy/ })).toHaveTextContent('—');
    expect(screen.queryByText('Nazeer Marikar')).not.toBeInTheDocument();
    expect(analyticsAiApi.getCourierResults).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'View Galle' }));
    await waitFor(() =>
      expect(analyticsAiApi.getSuccessRate).toHaveBeenLastCalledWith(
        expect.any(String),
        expect.any(String),
        'GALLE',
        expect.anything()
      )
    );
    expect(screen.queryByRole('table', { name: 'Results per district' })).not.toBeInTheDocument();
  });

  it('shows a dispatcher their couriers by name, never other districts', async () => {
    open('DISPATCHER');

    const table = await screen.findByRole('table', { name: 'Results per courier' });
    expect(within(table).getByRole('row', { name: /Nazeer Marikar/ })).toHaveTextContent('91.7%');
    expect(screen.queryByText(/5ffad75d/)).not.toBeInTheDocument();
    expect(analyticsAiApi.getDistrictResults).not.toHaveBeenCalled();
  });
});
