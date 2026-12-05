import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Camera, ImageOff } from 'lucide-react';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { Modal } from '@/design-system/primitives/Modal';
import { deliveryApi } from '@/services/api/deliveryApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';

export interface ProofOfDeliveryPanelProps {
  deliveryId: string;
  /** A return: the parcel went back to the sender, so it was "handed back to" someone. */
  returned?: boolean;
}

const timeFormat = new Intl.DateTimeFormat(undefined, {
  weekday: 'short',
  day: 'numeric',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit'
});

/** Object URL for the proof photo, revoked when the panel goes away. */
function usePhotoUrl(deliveryId: string, enabled: boolean) {
  const photo = useQuery({
    queryKey: ['proof-of-delivery', deliveryId, 'photo'],
    queryFn: () => deliveryApi.getProofOfDeliveryPhoto(deliveryId),
    enabled,
    staleTime: 5 * 60_000,
    retry: false
  });
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    if (!photo.data) {
      setUrl(null);
      return;
    }
    const next = URL.createObjectURL(photo.data);
    setUrl(next);
    return () => URL.revokeObjectURL(next);
  }, [photo.data]);
  return { url, loading: photo.isLoading, error: photo.error };
}

/**
 * The proof a courier saved when finishing a delivery: the photo, who received it, when, and the note.
 * Shown to the courier on the delivery (for 7 days) and to dispatchers of its district; the server
 * enforces both.
 */
export function ProofOfDeliveryPanel({ deliveryId, returned = false }: ProofOfDeliveryPanelProps) {
  const [enlarged, setEnlarged] = useState(false);
  const proof = useQuery({
    queryKey: ['proof-of-delivery', deliveryId],
    queryFn: () => deliveryApi.getProofOfDelivery(deliveryId),
    staleTime: 60_000,
    retry: false
  });
  const pod = proof.data;
  const photo = usePhotoUrl(deliveryId, Boolean(pod?.hasPhoto));
  const title = returned ? 'Proof of return' : 'Proof of delivery';
  const parcelAlt = returned ? 'The parcel as handed back' : 'The parcel as delivered';

  if (proof.isLoading) {
    return <div className="h-40 animate-pulse rounded-xl bg-canvas" aria-label={`Loading ${title.toLowerCase()}`} />;
  }
  if (proof.isError) {
    return (
      <StatusBanner tone="info" title={title}>
        {apiErrorMessage(proof.error, 'The proof could not be loaded.')}
      </StatusBanner>
    );
  }
  if (!pod) {
    return (
      <StatusBanner tone="warning" title={title}>
        No proof was saved for this delivery.
      </StatusBanner>
    );
  }

  const when = pod.verifiedAt ?? pod.createdAt;

  return (
    <section aria-label={title} className="space-y-3 rounded-xl border border-border-subtle bg-card p-4">
      <h2 className="flex items-center gap-2 text-sm font-bold text-primary">
        <Camera className="h-4 w-4 text-brand-primary" />
        {title}
      </h2>

      {pod.hasPhoto ? (
        photo.url ? (
          <button
            type="button"
            onClick={() => setEnlarged(true)}
            className="block w-full overflow-hidden rounded-lg border border-border-subtle bg-canvas"
            aria-label="Open the photo full size"
          >
            <img src={photo.url} alt={parcelAlt} className="max-h-64 w-full object-contain" />
          </button>
        ) : photo.error ? (
          <p className="flex items-center gap-2 rounded-lg bg-canvas p-3 text-sm text-secondary">
            <ImageOff className="h-4 w-4 shrink-0" />
            {apiErrorMessage(photo.error, 'The photo could not be loaded.')}
          </p>
        ) : (
          <div className="h-40 animate-pulse rounded-lg bg-canvas" aria-label="Loading the photo" />
        )
      ) : null}

      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-sm">
        <dt className="text-secondary">{returned ? 'Handed back to' : 'Received by'}</dt>
        <dd className="font-medium text-primary">{pod.recipientName || '—'}</dd>
        {when ? (
          <>
            <dt className="text-secondary">Time</dt>
            <dd className="tabular-nums text-primary">{timeFormat.format(new Date(when))}</dd>
          </>
        ) : null}
        {pod.note ? (
          <>
            <dt className="text-secondary">Note</dt>
            <dd className="text-primary">{pod.note}</dd>
          </>
        ) : null}
      </dl>

      {photo.url ? (
        <Modal open={enlarged} onClose={() => setEnlarged(false)} title={title} size="lg">
          <img src={photo.url} alt={`${parcelAlt}, full size`} className="mx-auto max-h-[70vh] object-contain" />
        </Modal>
      ) : null}
    </section>
  );
}
