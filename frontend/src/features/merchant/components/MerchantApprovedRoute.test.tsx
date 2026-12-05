import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { merchantApi, type MerchantApprovalResponse } from '@/services/api/merchantApi';
import { MerchantApprovedRoute } from './MerchantApprovedRoute';

const renderAt = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/merchant/webhooks']}>
        <Routes>
          <Route path="/merchant" element={<p>Dashboard</p>} />
          <Route
            path="/merchant/webhooks"
            element={
              <MerchantApprovedRoute>
                <p>Webhooks page</p>
              </MerchantApprovedRoute>
            }
          />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>
  );

const application = (status: string) => ({ status }) as MerchantApprovalResponse;

describe('MerchantApprovedRoute', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the page to an approved merchant', async () => {
    vi.spyOn(merchantApi, 'myApplication').mockResolvedValue(application('APPROVED'));
    renderAt();
    expect(await screen.findByText('Webhooks page')).toBeInTheDocument();
  });

  it.each([
    ['under review', application('PENDING')],
    ['suspended', application('SUSPENDED')],
    ['not applied yet', null]
  ])('sends a merchant who is %s to the dashboard', async (_label, app) => {
    vi.spyOn(merchantApi, 'myApplication').mockResolvedValue(app);
    renderAt();
    expect(await screen.findByText('Dashboard')).toBeInTheDocument();
    expect(screen.queryByText('Webhooks page')).not.toBeInTheDocument();
  });
});
