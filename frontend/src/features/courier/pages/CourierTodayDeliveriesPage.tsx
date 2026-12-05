import { useState, useEffect, useCallback, useMemo } from 'react';
import { useNavigate } from 'react-router-dom';
import { isOpenForCourier } from '@/types/fsm';
import { failureLabel } from '@/utils/failureReasons';
import { deliveryApi, type DeliverySessionResponse } from '@/services/api/deliveryApi';
import { SurfaceCard } from '@/design-system/components/SurfaceCard/SurfaceCard';
import { FsmStatusBadge } from '@/design-system/components/FsmStatusBadge/FsmStatusBadge';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { Button } from '@/design-system/primitives/Button';
import { Input } from '@/design-system/primitives/Input';
import { ChoiceChip } from '@/design-system/components/ChoiceChip/ChoiceChip';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import { districtLabel } from '@/features/profile/profileFormat';
import { cn } from '@/utils/cn';
import { courierDays } from '../utils/courierDays';
import { Package, RefreshCw, ChevronRight, ArrowRight } from 'lucide-react';

const isDone = (item: DeliverySessionResponse) =>
  item.currentState === 'DELIVERED' ||
  item.currentState === 'RETURNED' ||
  item.currentState === 'AT_ORIGIN_HUB';

const isFailed = (item: DeliverySessionResponse) =>
  item.currentState === 'FAILED' || item.currentState === 'CANCELLED';

type FilterTab = 'all' | 'active' | 'done' | 'failed';

const time = (iso?: string | null) =>
  iso ? new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) : null;

/** The courier's deliveries for today or one of the 6 days before, with a way into each one. */
export function CourierTodayDeliveriesPage() {
  const navigate = useNavigate();
  const [deliveries, setDeliveries] = useState<DeliverySessionResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [activeTab, setActiveTab] = useState<FilterTab>('all');
  const [searchQuery, setSearchQuery] = useState('');
  // Recomputed per render so the list rolls over at midnight; the chosen day is kept by its date.
  const days = courierDays();
  const [dayIso, setDayIso] = useState(days[0].iso);
  const day = days.find((d) => d.iso === dayIso) ?? days[0];
  const isToday = day.iso === days[0].iso;

  const loadDeliveries = useCallback(
    async (isRefresh = false) => {
      try {
        if (isRefresh) setRefreshing(true);
        else setLoading(true);
        setErrorMsg(null);
        // "today" also brings unfinished deliveries from earlier days; a past day lists just that day.
        const data = await deliveryApi.getMyDeliveries(isToday ? 'today' : day.iso);
        setDeliveries(data || []);
      } catch (err: unknown) {
        setErrorMsg(apiErrorMessage(err, 'Your deliveries could not be loaded.'));
      } finally {
        setLoading(false);
        setRefreshing(false);
      }
    },
    [isToday, day.iso]
  );

  useEffect(() => {
    loadDeliveries();
  }, [loadDeliveries]);

  const counts = useMemo(() => {
    const done = deliveries.filter(isDone).length;
    const failed = deliveries.filter(isFailed).length;
    return { all: deliveries.length, active: deliveries.length - done - failed, done, failed };
  }, [deliveries]);

  const filteredDeliveries = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    return deliveries.filter((item) => {
      if (activeTab === 'active' && !isOpenForCourier(item.currentState)) return false;
      if (activeTab === 'done' && !isDone(item)) return false;
      if (activeTab === 'failed' && !isFailed(item)) return false;
      if (!query) return true;
      return [item.trackingNumber, districtLabel(item.pickupDistrict), districtLabel(item.deliveryDistrict)].some(
        (value) => value?.toLowerCase().includes(query)
      );
    });
  }, [deliveries, activeTab, searchQuery]);

  const filters: { id: FilterTab; label: string }[] = [
    { id: 'all', label: 'All' },
    { id: 'active', label: 'To do' },
    { id: 'done', label: 'Done' },
    { id: 'failed', label: 'Failed' }
  ];

  return (
    <main className="mx-auto max-w-3xl space-y-4 p-4 pb-24 md:p-6" data-density="kinetic">
      <header className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          <h1 className="text-2xl font-bold tracking-tight text-primary md:text-3xl">My deliveries</h1>
          <p className="text-sm text-secondary">{day.longLabel}</p>
        </div>
        <Button
          variant="secondary"
          onClick={() => loadDeliveries(true)}
          disabled={loading || refreshing}
          aria-label="Refresh"
          className="min-h-target min-w-target shrink-0"
        >
          <RefreshCw className={cn('h-5 w-5', refreshing && 'animate-spin text-brand-primary')} />
          <span className="hidden sm:inline">Refresh</span>
        </Button>
      </header>

      {/* Day picker: today and the 6 days before. Older days are with the dispatcher. */}
      <div role="group" aria-label="Day" className="-mx-1 flex gap-2 overflow-x-auto px-1 pb-1">
        {days.map((d) => (
          <ChoiceChip
            key={d.iso}
            selected={d.iso === day.iso}
            onClick={() => setDayIso(d.iso)}
            className="min-h-target shrink-0 whitespace-nowrap px-4"
          >
            {d.label}
          </ChoiceChip>
        ))}
      </div>

      {/* Filters double as the day's counts. */}
      <div role="group" aria-label="Show" className="grid grid-cols-4 gap-2">
        {filters.map((filter) => (
          <ChoiceChip
            key={filter.id}
            selected={activeTab === filter.id}
            onClick={() => setActiveTab(filter.id)}
            className="min-h-target flex-col justify-center gap-0.5 rounded-xl px-2"
          >
            <span className="text-lg font-bold tabular-nums leading-none">{counts[filter.id]}</span>
            <span className="text-xs">{filter.label}</span>
          </ChoiceChip>
        ))}
      </div>

      <Input
        variant="search"
        value={searchQuery}
        onChange={(event) => setSearchQuery(event.target.value)}
        onClear={() => setSearchQuery('')}
        placeholder="Search deliveries"
        aria-label="Search deliveries"
      />

      {errorMsg ? (
        <StatusBanner tone="danger" title="Could not load">
          <span className="block">{errorMsg}</span>
          <Button variant="secondary" className="mt-2 min-h-target" onClick={() => loadDeliveries()}>
            Try again
          </Button>
        </StatusBanner>
      ) : null}

      <section aria-label="Deliveries" className="space-y-3">
        {loading ? (
          [1, 2, 3].map((i) => <div key={i} className="h-28 animate-pulse rounded-xl bg-elevated" />)
        ) : filteredDeliveries.length === 0 ? (
          <SurfaceCard bodyClassName="flex flex-col items-center gap-2 py-10 text-center">
            <Package className="h-10 w-10 text-muted" />
            <h2 className="text-base font-bold text-primary">
              {deliveries.length === 0
                ? isToday
                  ? 'No deliveries today'
                  : 'No deliveries on this day'
                : 'Nothing matches'}
            </h2>
            {deliveries.length > 0 ? (
              <Button
                variant="secondary"
                className="mt-2 min-h-target"
                onClick={() => {
                  setActiveTab('all');
                  setSearchQuery('');
                }}
              >
                Show all
              </Button>
            ) : null}
          </SurfaceCard>
        ) : (
          filteredDeliveries.map((delivery) => {
            const finished = isDone(delivery) || isFailed(delivery);
            const handedIn = delivery.currentState === 'AT_ORIGIN_HUB';
            const times = [
              time(delivery.pickupAt) ? `Picked up ${time(delivery.pickupAt)}` : null,
              time(delivery.deliveredAt) ? `Delivered ${time(delivery.deliveredAt)}` : null,
              time(delivery.returnedAt) ? `Returned ${time(delivery.returnedAt)}` : null
            ].filter(Boolean);
            return (
              <SurfaceCard
                key={delivery.deliveryId}
                bodyClassName="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between"
              >
                <div className="min-w-0 space-y-1.5">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-mono text-base font-bold tabular-nums text-primary">
                      {delivery.trackingNumber}
                    </span>
                    <FsmStatusBadge state={delivery.currentState || 'ASSIGNED'} size="sm" />
                  </div>
                  <p className="flex flex-wrap items-center gap-1.5 text-sm font-medium text-primary">
                    {districtLabel(delivery.pickupDistrict) || '—'}
                    <ArrowRight aria-label="to" className="h-4 w-4 shrink-0 text-muted" />
                    {districtLabel(delivery.deliveryDistrict) || '—'}
                  </p>
                  {times.length ? (
                    <p className="text-xs tabular-nums text-secondary">{times.join(' · ')}</p>
                  ) : null}
                  {delivery.attemptCount && delivery.attemptCount > 0 ? (
                    <p className="text-xs font-medium text-status-warning-fg">
                      {delivery.attemptCount} failed {delivery.attemptCount === 1 ? 'attempt' : 'attempts'}
                    </p>
                  ) : null}
                  {delivery.failedReason ? (
                    <p className="text-xs font-medium text-status-danger-fg">{failureLabel(delivery.failedReason)}</p>
                  ) : null}
                </div>

                {handedIn ? (
                  <span className="text-sm text-secondary sm:shrink-0">Handed in at the hub</span>
                ) : (
                  <Button
                    variant={finished ? 'secondary' : 'primary'}
                    onClick={() => navigate(`/courier/delivery/${delivery.deliveryId}`)}
                    className="min-h-target w-full justify-center sm:w-auto sm:shrink-0"
                  >
                    {finished ? 'View details' : 'Open'}
                    <ChevronRight className="h-5 w-5" />
                  </Button>
                )}
              </SurfaceCard>
            );
          })
        )}
      </section>
    </main>
  );
}

export default CourierTodayDeliveriesPage;
