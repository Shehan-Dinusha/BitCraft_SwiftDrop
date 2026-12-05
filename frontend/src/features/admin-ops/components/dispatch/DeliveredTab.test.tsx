import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { DeliverySessionResponse } from '@/services/api/deliveryApi';
import { DeliveredTab, matchesFinished } from './DeliveredTab';

const delivery = (id: string, over: Partial<DeliverySessionResponse> = {}): DeliverySessionResponse => ({
  deliveryId: id,
  trackingNumber: `SD-${id}`,
  currentState: 'DELIVERED',
  pickupDistrict: 'COLOMBO',
  deliveryDistrict: 'COLOMBO',
  courierName: 'Kamal Perera',
  merchantName: 'Lagoon Catch Exports',
  deliveredAt: '2026-12-04T06:30:00Z',
  ...over
});

const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Colombo' }).format(new Date());

describe('matchesFinished', () => {
  it('finds a parcel by tracking number, courier, shop or district', () => {
    const d = delivery('1', { deliveryDistrict: 'GALLE' });
    expect(matchesFinished(d, '')).toBe(true);
    expect(matchesFinished(d, 'sd-1')).toBe(true);
    expect(matchesFinished(d, 'kamal')).toBe(true);
    expect(matchesFinished(d, 'lagoon')).toBe(true);
    expect(matchesFinished(d, 'galle')).toBe(true);
    expect(matchesFinished(d, 'kandy')).toBe(false);
  });
});

describe('DeliveredTab', () => {
  it('lists the outcome and direction of each parcel and opens its proof', () => {
    const onOpen = vi.fn();
    const sentOut = delivery('1', { deliveryDistrict: 'GALLE' });
    render(
      <DeliveredTab
        deliveries={[
          sentOut,
          delivery('2', { pickupDistrict: 'KANDY' }),
          delivery('3', { currentState: 'RETURNED', deliveredAt: undefined, returnedAt: '2026-12-04T09:00:00Z' })
        ]}
        district="COLOMBO"
        day={today}
        onDayChange={vi.fn()}
        searching={false}
        onOpen={onOpen}
      />
    );
    expect(screen.getByText('Sent out')).toBeInTheDocument();
    expect(screen.getByText('Received')).toBeInTheDocument();
    expect(screen.getByText('Returned')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'View proof for SD-1' }));
    expect(onOpen).toHaveBeenCalledWith(sentOut);
  });

  it('changes the day from the chips', () => {
    const onDayChange = vi.fn();
    render(
      <DeliveredTab deliveries={[]} district="COLOMBO" day={today} onDayChange={onDayChange} searching={false} onOpen={vi.fn()} />
    );
    expect(screen.getByText('Nothing delivered on this day')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Yesterday' }));
    expect(onDayChange).toHaveBeenCalledTimes(1);
    expect(onDayChange.mock.calls[0][0]).not.toBe(today);
  });
});
