import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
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
});
