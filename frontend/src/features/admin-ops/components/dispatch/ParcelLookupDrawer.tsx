import { useEffect, useState, type FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowRight, Search } from 'lucide-react';
import { Button, StatusBanner } from '@/design-system';
import { FsmStatusBadge } from '@/design-system/components/FsmStatusBadge/FsmStatusBadge';
import { ModalDrawerShell } from '@/design-system/components/ModalDrawerShell/ModalDrawerShell';
import { Input } from '@/design-system/primitives/Input';
import { deliveryApi } from '@/services/api/deliveryApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import { districtLabel } from '@/features/profile/profileFormat';
import { ProofOfDeliveryPanel } from '@/features/proof-of-delivery/ProofOfDeliveryPanel';

export interface ParcelLookupDrawerProps {
  open: boolean;
  onClose: () => void;
  /** Filled in when the drawer opens, e.g. from the board's search box. */
  initialTrackingNumber?: string;
}

const timeFormat = new Intl.DateTimeFormat(undefined, {
  day: 'numeric',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit'
});
const at = (iso?: string | null) => (iso ? timeFormat.format(new Date(iso)) : null);

/**
 * Finds any parcel of the dispatcher's district by tracking number, finished ones included, and shows
 * its proof of delivery or return. The board's queues only hold work still in progress.
 */
export function ParcelLookupDrawer({ open, onClose, initialTrackingNumber = '' }: ParcelLookupDrawerProps) {
  const [input, setInput] = useState(initialTrackingNumber);
  const [trackingNumber, setTrackingNumber] = useState('');

  useEffect(() => {
    if (!open) return;
    const start = initialTrackingNumber.trim().toUpperCase();
    setInput(start);
    setTrackingNumber(start);
  }, [open, initialTrackingNumber]);

  const delivery = useQuery({
    queryKey: ['delivery-by-tracking', trackingNumber],
    queryFn: () => deliveryApi.getDeliveryByTrackingNumber(trackingNumber),
    enabled: open && trackingNumber !== '',
    retry: false
  });

  const submit = (event: FormEvent) => {
    event.preventDefault();
    setTrackingNumber(input.trim().toUpperCase());
  };

  const found = delivery.data;
  const state = found?.currentState;
  const finished = state === 'DELIVERED' || state === 'RETURNED';

  return (
    <ModalDrawerShell mode="drawer" size="sm" open={open} onClose={onClose} title="Find a parcel" density="compact">
      <div className="space-y-4">
        <form onSubmit={submit} className="flex items-end gap-2">
          <Input
            density="compact"
            value={input}
            onChange={(event) => setInput(event.target.value)}
            placeholder="Tracking number"
            aria-label="Tracking number"
            className="flex-1 font-mono tabular-nums"
            autoFocus
          />
          <Button type="submit" density="compact" leftIcon={<Search />} disabled={!input.trim()}>
            Find
          </Button>
        </form>

        {delivery.isFetching ? <div className="h-24 animate-pulse rounded-lg bg-canvas" /> : null}

        {delivery.isError && !delivery.isFetching ? (
          <StatusBanner tone="warning" title="Not found">
            {apiErrorMessage(delivery.error, 'No parcel with that tracking number.')}
          </StatusBanner>
        ) : null}

        {found && !delivery.isFetching ? (
          <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="font-mono text-sm font-bold tabular-nums text-primary">{found.trackingNumber}</span>
              {state ? <FsmStatusBadge state={state} density="compact" /> : null}
            </div>
            <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-sm">
              <dt className="text-secondary">Route</dt>
              <dd className="flex items-center gap-1 text-primary">
                {found.pickupDistrict ? districtLabel(found.pickupDistrict) : '—'}
                <ArrowRight className="h-3.5 w-3.5 text-muted" />
                {found.deliveryDistrict ? districtLabel(found.deliveryDistrict) : '—'}
              </dd>
              <dt className="text-secondary">Courier</dt>
              <dd className="text-primary">{found.courierName ?? '—'}</dd>
              {at(found.deliveredAt) ? (
                <>
                  <dt className="text-secondary">Delivered</dt>
                  <dd className="tabular-nums text-primary">{at(found.deliveredAt)}</dd>
                </>
              ) : null}
              {at(found.returnedAt) ? (
                <>
                  <dt className="text-secondary">Returned</dt>
                  <dd className="tabular-nums text-primary">{at(found.returnedAt)}</dd>
                </>
              ) : null}
            </dl>
            {finished && found.deliveryId ? (
              <ProofOfDeliveryPanel deliveryId={found.deliveryId} returned={state === 'RETURNED'} />
            ) : null}
          </div>
        ) : null}
      </div>
    </ModalDrawerShell>
  );
}
