import { useState } from 'react';
import { keepPreviousData, useQuery, type UseQueryResult } from '@tanstack/react-query';
import { Button, Drawer, HighDensityDataGrid, Pagination, Skeleton, StatusBanner } from '@/design-system';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import {
  webhookApi,
  type DeliveryDetailResponse,
  type DeliveryHistoryResponse,
  type DeliveryStatus,
  type WebhookDeliveryAttemptResponse,
  type WebhookEndpointResponse
} from '@/services/api/webhookApi';

export const DELIVERY_HISTORY_KEY = ['webhooks', 'deliveries'] as const;
const PAGE_SIZE = 20;
/** While a delivery is waiting or being sent, the page keeps itself up to date. */
const REFRESH_MS = 10_000;

const STATUS: Record<DeliveryStatus, { text: string; tone: string }> = {
  SUCCEEDED: { text: 'Delivered', tone: 'bg-status-success-bg text-status-success-fg' },
  DEAD: { text: 'Failed', tone: 'bg-status-danger-bg text-status-danger-fg' },
  RETRY: { text: 'Retrying', tone: 'bg-status-warning-bg text-status-warning-fg' },
  PENDING: { text: 'Waiting', tone: 'bg-status-info-bg text-status-info-fg' },
  IN_FLIGHT: { text: 'Sending', tone: 'bg-status-info-bg text-status-info-fg' }
};

const FILTERS: { value: DeliveryStatus | undefined; label: string }[] = [
  { value: undefined, label: 'All' },
  { value: 'SUCCEEDED', label: 'Delivered' },
  { value: 'RETRY', label: 'Retrying' },
  { value: 'DEAD', label: 'Failed' },
  { value: 'PENDING', label: 'Waiting' },
  { value: 'IN_FLIGHT', label: 'Sending' }
];

const active = (status?: DeliveryStatus) =>
  status === 'PENDING' || status === 'IN_FLIGHT' || status === 'RETRY';

const when = (value?: string | null) =>
  value
    ? new Date(value).toLocaleString('en-GB', {
        day: 'numeric',
        month: 'short',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit'
      })
    : '—';

function StatusPill({ status }: { status?: DeliveryStatus }) {
  const state = status ? STATUS[status] : undefined;
  if (!state) return <span>—</span>;
  return (
    <span className={`rounded-full px-2 py-0.5 text-caption font-semibold ${state.tone}`}>{state.text}</span>
  );
}

/** "HTTP 200", the failure class when there was no response, or "—" before the first attempt. */
function lastResult(row: DeliveryHistoryResponse) {
  if (row.lastHttpStatus != null) return `HTTP ${row.lastHttpStatus}`;
  return row.errorClass ?? '—';
}

function attemptResult(attempt: WebhookDeliveryAttemptResponse) {
  if (attempt.httpStatusCode != null) return `HTTP ${attempt.httpStatusCode}`;
  return attempt.errorClass ?? (attempt.success ? 'OK' : 'NO RESPONSE');
}

type Row = DeliveryHistoryResponse & { id: string };

/**
 * Every event sent to the merchant's endpoints, in any state, and the attempts of each. Read only: failed events are
 * replayed from the Failed events table. The backend limits the list to the caller's own business.
 */
export function DeliveryHistoryTable({ endpoints = [] }: { endpoints?: WebhookEndpointResponse[] }) {
  const [status, setStatus] = useState<DeliveryStatus | undefined>(undefined);
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<DeliveryHistoryResponse | null>(null);

  const history = useQuery({
    queryKey: [...DELIVERY_HISTORY_KEY, status ?? 'all', page],
    queryFn: () => webhookApi.listDeliveries({ status, page, size: PAGE_SIZE }),
    placeholderData: keepPreviousData,
    retry: 1,
    refetchInterval: ({ state }) =>
      state.data?.content?.some((row) => active(row.status)) ? REFRESH_MS : false
  });

  const deliveryId = selected?.deliveryId;
  const detail = useQuery({
    queryKey: [...DELIVERY_HISTORY_KEY, 'detail', deliveryId],
    queryFn: () => webhookApi.getDelivery(deliveryId as string),
    enabled: Boolean(deliveryId),
    retry: 1
  });

  const endpointLabel = (endpointId?: string) => {
    const endpoint = endpoints.find((ep) => ep.endpointId === endpointId);
    return endpoint?.description || endpoint?.targetUrl || (endpointId ? `${endpointId.slice(0, 8)}…` : '—');
  };

  const chooseStatus = (value: DeliveryStatus | undefined) => {
    setStatus(value);
    setPage(0);
  };

  const filters = (
    <div className="flex flex-wrap gap-1.5" role="group" aria-label="Filter by status">
      {FILTERS.map((filter) => (
        <Button
          key={filter.label}
          density="compact"
          variant={status === filter.value ? 'primary' : 'outline'}
          aria-pressed={status === filter.value}
          onClick={() => chooseStatus(filter.value)}
        >
          {filter.label}
        </Button>
      ))}
    </div>
  );

  let body;
  if (history.isLoading) {
    body = <Skeleton preset="table-row" />;
  } else if (history.isError && !history.data) {
    body = (
      <StatusBanner tone="danger" title="Delivery history could not be loaded">
        {apiErrorMessage(history.error, 'Please try again.')}
      </StatusBanner>
    );
  } else {
    const data = history.data;
    const rows: Row[] = (data?.content ?? []).map((row) => ({ ...row, id: row.deliveryId ?? '' }));
    body = (
      <>
        <HighDensityDataGrid<Row>
          rows={rows}
          label="Delivery history"
          density="compact"
          emptyMessage={status ? 'No events with this status.' : 'No events sent yet.'}
          columns={[
            { key: 'eventType', label: 'Event' },
            { key: 'trackingNumber', label: 'Parcel', render: (row) => row.trackingNumber ?? '—' },
            { key: 'endpointId', label: 'Endpoint', render: (row) => endpointLabel(row.endpointId) },
            { key: 'status', label: 'Status', render: (row) => <StatusPill status={row.status} /> },
            { key: 'attempts', label: 'Attempts', align: 'right' },
            { key: 'lastHttpStatus', label: 'Last result', render: lastResult },
            { key: 'createdAt', label: 'Created', render: (row) => when(row.createdAt) },
            {
              key: 'id',
              label: 'Details',
              align: 'right',
              render: (row) => (
                <Button
                  density="compact"
                  variant="ghost"
                  aria-label={`Attempts of ${row.eventType} for ${row.trackingNumber ?? 'this parcel'}`}
                  onClick={() => setSelected(row)}
                >
                  Attempts
                </Button>
              )
            }
          ]}
        />
        {data && data.totalElements != null && data.totalElements > PAGE_SIZE ? (
          <Pagination
            page={page + 1}
            pageSize={PAGE_SIZE}
            total={data.totalElements}
            itemLabel="events"
            onPageChange={(next) => setPage(next - 1)}
          />
        ) : null}
      </>
    );
  }

  return (
    <div className="space-y-3">
      {filters}
      {body}
      <Drawer
        open={selected !== null}
        onClose={() => setSelected(null)}
        title={selected ? `${selected.eventType} · ${selected.trackingNumber ?? 'no tracking number'}` : 'Delivery'}
        size="md"
      >
        <DeliveryDetail delivery={selected} detail={detail} endpointLabel={endpointLabel} />
      </Drawer>
    </div>
  );
}

function DeliveryDetail({
  delivery,
  detail,
  endpointLabel
}: {
  delivery: DeliveryHistoryResponse | null;
  detail: UseQueryResult<DeliveryDetailResponse>;
  endpointLabel: (endpointId?: string) => string;
}) {
  if (!delivery) return null;
  if (detail.isLoading) return <Skeleton preset="table-row" />;
  if (detail.isError) {
    return (
      <StatusBanner tone="danger" title="Attempts could not be loaded">
        {apiErrorMessage(detail.error, 'Please try again.')}
      </StatusBanner>
    );
  }
  const current = detail.data?.delivery ?? delivery;
  const attempts = detail.data?.attempts ?? [];
  return (
    <div className="space-y-4 text-xs">
      <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1.5">
        <dt className="text-secondary">Status</dt>
        <dd>
          <StatusPill status={current.status} />
        </dd>
        <dt className="text-secondary">Endpoint</dt>
        <dd className="break-all">{endpointLabel(current.endpointId)}</dd>
        <dt className="text-secondary">Event ID</dt>
        <dd className="break-all font-mono">{current.eventId}</dd>
        <dt className="text-secondary">Delivery ID</dt>
        <dd className="break-all font-mono">{current.deliveryId}</dd>
        <dt className="text-secondary">Happened</dt>
        <dd>{when(current.occurredAt)}</dd>
        {current.nextAttemptAt ? (
          <>
            <dt className="text-secondary">Next attempt</dt>
            <dd>{when(current.nextAttemptAt)}</dd>
          </>
        ) : null}
        {current.replayOfDeliveryId ? (
          <>
            <dt className="text-secondary">Replay of</dt>
            <dd className="break-all font-mono">{current.replayOfDeliveryId}</dd>
          </>
        ) : null}
      </dl>
      {current.status === 'DEAD' && !current.replayOfDeliveryId ? (
        <p className="text-secondary">To send it again, use Replay in Failed events.</p>
      ) : null}
      <section className="space-y-2">
        <h3 className="text-sm font-semibold text-primary">Attempts</h3>
        {attempts.length === 0 ? (
          <p className="text-secondary">No attempts yet.</p>
        ) : (
          <ol className="space-y-2">
            {attempts.map((attempt) => (
              <li
                key={attempt.attemptId}
                className="flex items-start justify-between gap-3 rounded-lg border border-border-subtle bg-surface-subtle p-2.5"
              >
                <div className="space-y-0.5">
                  <div className="flex items-center gap-2">
                    <span className="font-semibold text-primary">Attempt {attempt.attemptNumber}</span>
                    <span
                      className={`rounded px-1.5 text-[10px] font-bold ${
                        attempt.success
                          ? 'bg-status-success-bg text-status-success-fg'
                          : 'bg-status-danger-bg text-status-danger-fg'
                      }`}
                    >
                      {attemptResult(attempt)}
                    </span>
                    {attempt.latencyMs != null ? (
                      <span className="tabular-nums text-secondary">{attempt.latencyMs} ms</span>
                    ) : null}
                  </div>
                  {attempt.errorMessage ? (
                    <p className="text-status-danger-fg">{attempt.errorMessage}</p>
                  ) : null}
                </div>
                <span className="shrink-0 text-secondary">{when(attempt.attemptedAt)}</span>
              </li>
            ))}
          </ol>
        )}
      </section>
    </div>
  );
}

export default DeliveryHistoryTable;
