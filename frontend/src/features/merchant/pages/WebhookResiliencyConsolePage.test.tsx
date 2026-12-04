import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { webhookApi } from '@/services/api/webhookApi';
import { WebhookResiliencyConsolePage } from './WebhookResiliencyConsolePage';

describe('WebhookResiliencyConsolePage, event choice', () => {
  afterEach(() => vi.restoreAllMocks());

  it('explains the Order created checkbox without changing the default selection', async () => {
    vi.spyOn(webhookApi, 'listEndpoints').mockResolvedValue([]);
    vi.spyOn(webhookApi, 'listDeliveries').mockResolvedValue({
      content: [],
      page: 0,
      size: 20,
      totalElements: 0,
      totalPages: 0,
      hasNext: false,
      hasPrevious: false
    });
    vi.spyOn(webhookApi, 'listFailedDeliveries').mockResolvedValue([]);

    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MemoryRouter>
          <WebhookResiliencyConsolePage />
        </MemoryRouter>
      </QueryClientProvider>
    );

    fireEvent.click((await screen.findAllByRole('button', { name: 'Add endpoint' }))[0]);
    const dialog = await screen.findByRole('dialog', { name: 'Add endpoint' });

    const orderCreated = within(dialog).getByRole('checkbox', { name: 'Order created' });
    expect(orderCreated).not.toBeChecked();
    expect(orderCreated).toHaveAccessibleDescription(
      /Parcel status changed already includes CREATED and every later status\..*two messages for each new order/
    );
    expect(within(dialog).getByRole('checkbox', { name: 'Parcel status changed' })).toBeChecked();
  });
});
