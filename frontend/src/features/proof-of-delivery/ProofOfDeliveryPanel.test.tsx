import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AxiosError, AxiosHeaders } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { deliveryApi } from '@/services/api/deliveryApi';
import { ProofOfDeliveryPanel } from './ProofOfDeliveryPanel';

const show = (returned = false) =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <ProofOfDeliveryPanel deliveryId="d1" returned={returned} />
    </QueryClientProvider>
  );

const forbidden = (message: string) =>
  new AxiosError('Request failed with status code 403', '403', undefined, undefined, {
    status: 403,
    statusText: 'Forbidden',
    headers: {},
    config: { headers: new AxiosHeaders() },
    data: { message }
  });

describe('ProofOfDeliveryPanel', () => {
  beforeEach(() => {
    vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:pod'), revokeObjectURL: vi.fn() }));
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('shows the photo, who received it, and the note', async () => {
    vi.spyOn(deliveryApi, 'getProofOfDelivery').mockResolvedValue({
      verified: true,
      recipientName: 'Umar Ali',
      note: 'Left with the guard',
      hasPhoto: true,
      verifiedAt: '2026-12-05T03:58:00Z'
    });
    vi.spyOn(deliveryApi, 'getProofOfDeliveryPhoto').mockResolvedValue(new Blob(['x'], { type: 'image/jpeg' }));

    show();

    expect(await screen.findByRole('img', { name: 'The parcel as delivered' })).toHaveAttribute('src', 'blob:pod');
    expect(screen.getByText('Received by')).toBeInTheDocument();
    expect(screen.getByText('Umar Ali')).toBeInTheDocument();
    expect(screen.getByText('Left with the guard')).toBeInTheDocument();
  });

  it('says "handed back to" for a return', async () => {
    vi.spyOn(deliveryApi, 'getProofOfDelivery').mockResolvedValue({
      verified: true,
      recipientName: 'Shop owner',
      hasPhoto: false
    });

    show(true);

    expect(await screen.findByText('Handed back to')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Proof of return' })).toBeInTheDocument();
  });

  it("shows the server's reason when a courier's 7 days are over", async () => {
    vi.spyOn(deliveryApi, 'getProofOfDelivery').mockRejectedValue(
      forbidden('Couriers can see proof of delivery from the last 7 days. Ask your dispatcher for older ones.')
    );

    show();

    expect(await screen.findByText(/Ask your dispatcher for older ones/)).toBeInTheDocument();
  });

  it('explains a photo that is no longer available', async () => {
    vi.spyOn(deliveryApi, 'getProofOfDelivery').mockResolvedValue({
      verified: true,
      recipientName: 'Umar Ali',
      hasPhoto: true
    });
    vi.spyOn(deliveryApi, 'getProofOfDeliveryPhoto').mockRejectedValue(
      forbidden('The photo is no longer available')
    );

    show();

    expect(await screen.findByText('The photo is no longer available')).toBeInTheDocument();
  });
});
