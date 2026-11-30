import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  webhookApi,
  type DeliveryHistoryPage,
  type DeliveryHistoryResponse
} from '@/services/api/webhookApi';
import { DeliveryHistoryTable } from './DeliveryHistoryTable';

const row = (over: DeliveryHistoryResponse): DeliveryHistoryResponse => ({
  eventType: 'parcel.status.changed',
  endpointId: 'ep-1',
  attempts: 1,
  createdAt: '2026-11-29T08:00:00Z',
  ...over
});

const page = (content: DeliveryHistoryResponse[], over: Partial<DeliveryHistoryPage> = {}): DeliveryHistoryPage => ({
  content,
  page: 0,
  size: 20,
  totalElements: content.length,
  totalPages: content.length ? 1 : 0,
  hasNext: false,
  hasPrevious: false,
  ...over
});

function renderTable() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <DeliveryHistoryTable endpoints={[{ endpointId: 'ep-1', targetUrl: 'https://shop.example.com/hook', description: 'Main shop' }]} />
    </QueryClientProvider>
  );
}

describe('DeliveryHistoryTable', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows delivered, retrying and failed events with their last result', async () => {
    vi.spyOn(webhookApi, 'listDeliveries').mockResolvedValue(
      page([
        row({ deliveryId: 'a', trackingNumber: 'SD-A', status: 'SUCCEEDED', attempts: 2, lastHttpStatus: 200 }),
        row({ deliveryId: 'b', trackingNumber: 'SD-B', status: 'RETRY', errorClass: 'TIMEOUT' }),
        row({ deliveryId: 'c', trackingNumber: 'SD-C', status: 'DEAD', attempts: 4, lastHttpStatus: 503 })
      ])
    );
    renderTable();

    expect(await screen.findByText('SD-A')).toBeInTheDocument();
    const table = within(screen.getByRole('table', { name: 'Delivery history' }));
    expect(table.getByText('Delivered')).toBeInTheDocument();
    expect(table.getByText('Retrying')).toBeInTheDocument();
    expect(table.getByText('Failed')).toBeInTheDocument();
    expect(table.getByText('HTTP 200')).toBeInTheDocument();
    expect(table.getByText('HTTP 503')).toBeInTheDocument();
    expect(table.getByText('TIMEOUT')).toBeInTheDocument();
    expect(table.getAllByText('Main shop')).toHaveLength(3);
    // Read only: replay lives in the Failed events table.
    expect(screen.queryByRole('button', { name: /^Replay/ })).not.toBeInTheDocument();
  });

  it('says so when nothing has been sent', async () => {
    vi.spyOn(webhookApi, 'listDeliveries').mockResolvedValue(page([]));
    renderTable();

    expect(await screen.findByText('No events sent yet.')).toBeInTheDocument();
  });

  it('shows an error when the history cannot be loaded', async () => {
    vi.spyOn(webhookApi, 'listDeliveries').mockRejectedValue(new Error('boom'));
    renderTable();

    // The component retries once before it reports the error.
    expect(
      await screen.findByText('Delivery history could not be loaded', undefined, { timeout: 5000 })
    ).toBeInTheDocument();
  });

  it('filters by status from the first page', async () => {
    const list = vi.spyOn(webhookApi, 'listDeliveries').mockResolvedValue(page([]));
    renderTable();
    await screen.findByText('No events sent yet.');

    fireEvent.click(within(screen.getByRole('group', { name: 'Filter by status' })).getByRole('button', { name: 'Failed' }));

    await waitFor(() => expect(list).toHaveBeenLastCalledWith({ status: 'DEAD', page: 0, size: 20 }));
    expect(await screen.findByText('No events with this status.')).toBeInTheDocument();
  });

  it('pages through the history', async () => {
    const list = vi
      .spyOn(webhookApi, 'listDeliveries')
      .mockResolvedValue(page([row({ deliveryId: 'a', trackingNumber: 'SD-A', status: 'SUCCEEDED' })], { totalElements: 45, totalPages: 3, hasNext: true }));
    renderTable();
    await screen.findByText('SD-A');

    fireEvent.click(screen.getByRole('button', { name: 'Next page' }));

    await waitFor(() => expect(list).toHaveBeenLastCalledWith({ status: undefined, page: 1, size: 20 }));
  });

  it('opens the attempts of one delivery, first attempt first', async () => {
    vi.spyOn(webhookApi, 'listDeliveries').mockResolvedValue(
      page([row({ deliveryId: 'a', eventId: 'ev-1', trackingNumber: 'SD-A', status: 'SUCCEEDED', attempts: 2 })])
    );
    const get = vi.spyOn(webhookApi, 'getDelivery').mockResolvedValue({
      delivery: row({ deliveryId: 'a', eventId: 'ev-1', trackingNumber: 'SD-A', status: 'SUCCEEDED', attempts: 2 }),
      attempts: [
        {
          attemptId: 'x1',
          attemptNumber: 1,
          success: false,
          httpStatusCode: 503,
          errorMessage: 'Endpoint returned a server error (HTTP 503)',
          attemptedAt: '2026-11-29T08:00:01Z'
        },
        { attemptId: 'x2', attemptNumber: 2, success: true, httpStatusCode: 200, latencyMs: 35, attemptedAt: '2026-11-29T08:00:31Z' }
      ]
    });
    renderTable();

    fireEvent.click(await screen.findByRole('button', { name: 'Attempts of parcel.status.changed for SD-A' }));

    await waitFor(() => expect(get).toHaveBeenCalledWith('a'));
    const items = await screen.findAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(within(items[0]).getByText('Attempt 1')).toBeInTheDocument();
    expect(within(items[0]).getByText('Endpoint returned a server error (HTTP 503)')).toBeInTheDocument();
    expect(within(items[1]).getByText('Attempt 2')).toBeInTheDocument();
    expect(within(items[1]).getByText('35 ms')).toBeInTheDocument();
    expect(screen.getByText('ev-1')).toBeInTheDocument();
  });
});
