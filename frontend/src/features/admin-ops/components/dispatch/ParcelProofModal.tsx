import { ArrowRight } from 'lucide-react';
import { FsmStatusBadge } from '@/design-system/components/FsmStatusBadge/FsmStatusBadge';
import { ModalDrawerShell } from '@/design-system/components/ModalDrawerShell/ModalDrawerShell';
import type { DeliverySessionResponse } from '@/services/api/deliveryApi';
import { districtLabel } from '@/features/profile/profileFormat';
import { ProofOfDeliveryPanel } from '@/features/proof-of-delivery/ProofOfDeliveryPanel';

export interface ParcelProofModalProps {
  /** The finished parcel to show; null closes the window. */
  delivery: DeliverySessionResponse | null;
  onClose: () => void;
}

const timeFormat = new Intl.DateTimeFormat(undefined, {
  weekday: 'short',
  day: 'numeric',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit'
});
const at = (iso?: string | null) => (iso ? timeFormat.format(new Date(iso)) : null);

function Row({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <>
      <dt className="text-secondary">{label}</dt>
      <dd className="min-w-0 text-primary">{children}</dd>
    </>
  );
}

/**
 * A delivered or returned parcel of the dispatcher's district with its proof: the parcel's details beside
 * the photo on a wide screen, one above the other on a narrow one.
 */
export function ParcelProofModal({ delivery, onClose }: ParcelProofModalProps) {
  const state = delivery?.currentState;
  const returned = state === 'RETURNED';
  return (
    <ModalDrawerShell
      mode="modal"
      size="lg"
      open={delivery !== null}
      onClose={onClose}
      title={delivery?.trackingNumber ?? 'Parcel'}
      density="compact"
    >
      {delivery ? (
        <div className="grid gap-4 md:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <section aria-label="Parcel" className="space-y-3">
            {state ? <FsmStatusBadge state={state} density="compact" /> : null}
            <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 text-sm">
              <Row label="Route">
                <span className="inline-flex flex-wrap items-center gap-1">
                  {districtLabel(delivery.pickupDistrict) || '—'}
                  <ArrowRight aria-label="to" className="h-3.5 w-3.5 text-muted" />
                  {districtLabel(delivery.deliveryDistrict) || '—'}
                </span>
              </Row>
              {delivery.merchantName ? <Row label="Shop">{delivery.merchantName}</Row> : null}
              <Row label="Courier">{delivery.courierName ?? '—'}</Row>
              {at(delivery.pickupAt) ? (
                <Row label="Picked up">
                  <span className="tabular-nums">{at(delivery.pickupAt)}</span>
                </Row>
              ) : null}
              {at(returned ? delivery.returnedAt : delivery.deliveredAt) ? (
                <Row label={returned ? 'Returned' : 'Delivered'}>
                  <span className="tabular-nums">{at(returned ? delivery.returnedAt : delivery.deliveredAt)}</span>
                </Row>
              ) : null}
            </dl>
          </section>
          {delivery.deliveryId ? (
            <ProofOfDeliveryPanel deliveryId={delivery.deliveryId} returned={returned} />
          ) : null}
        </div>
      ) : null}
    </ModalDrawerShell>
  );
}
