import { useQuery } from '@tanstack/react-query';
import { Button, StatusBanner, SurfaceCard } from '@/design-system';
import { HighDensityDataGrid } from '@/design-system/components/HighDensityDataGrid/HighDensityDataGrid';
import { MoneyAmount } from '@/design-system/components/MoneyAmount/MoneyAmount';
import { districtLabel } from '@/features/profile/profileFormat';
import { analyticsAiApi } from '@/services/api/analyticsAiApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import { cashApi, type SriLankanDistrict } from '@/services/api/cashApi';
import { useAuthStore } from '@/store/useAuthStore';

const rate = (percent: number | null) => (percent === null ? '—' : `${percent.toFixed(1)}%`);

interface PeriodProps {
  from: string;
  to: string;
}

/**
 * The admin's comparison of every district: orders and outcomes from analytics, revenue from the
 * cash ledger. Choosing a district narrows the whole page to it.
 */
export function DistrictResults({
  from,
  to,
  onChoose
}: PeriodProps & { onChoose: (district: SriLankanDistrict) => void }) {
  const userId = useAuthStore((state) => state.user?.id);
  const results = useQuery({
    queryKey: ['analytics-districts', userId, from, to],
    queryFn: ({ signal }) => analyticsAiApi.getDistrictResults(from, to, signal),
    refetchInterval: 60_000,
    retry: false
  });
  // The same query as the revenue section below, so it is fetched once.
  const revenue = useQuery({
    queryKey: ['cash-report', userId, 'all', from, to],
    queryFn: () => cashApi.report(from, to),
    refetchInterval: 60_000,
    retry: false
  });
  const revenueOf = new Map(
    (revenue.data?.districts ?? []).map((row) => [row.district, row.revenue])
  );
  const districts = new Set<SriLankanDistrict>([
    ...(results.data?.districts ?? []).map((row) => row.district as SriLankanDistrict),
    ...revenueOf.keys()
  ]);
  const rows = [...districts].sort().map((district) => {
    const counts = results.data?.districts.find((row) => row.district === district);
    return {
      id: district,
      district,
      name: districtLabel(district),
      created: counts?.created ?? 0,
      delivered: counts?.delivered ?? 0,
      failed: counts?.failed ?? 0,
      successRatePercent: counts?.successRatePercent ?? null,
      revenue: revenueOf.get(district) ?? 0
    };
  });

  return (
    <SurfaceCard density="compact" className="rounded-xl shadow-sm">
      <div className="space-y-3 p-2">
        <h2 className="text-base font-semibold">Districts</h2>
        {results.isError && (
          <StatusBanner tone="danger" title="District results could not be loaded">
            {apiErrorMessage(results.error, 'Check your connection and retry.')}
          </StatusBanner>
        )}
        {results.isPending ? (
          <p role="status">Loading districts…</p>
        ) : (
          <HighDensityDataGrid
            density="compact"
            label="Results per district"
            filterPlaceholder="Search districts"
            emptyMessage="No orders in this period"
            rows={rows}
            columns={[
              { key: 'name', label: 'District' },
              { key: 'created', label: 'Orders', align: 'right' },
              { key: 'delivered', label: 'Delivered', align: 'right' },
              { key: 'failed', label: 'Failed', align: 'right' },
              {
                key: 'successRatePercent',
                label: 'Success rate',
                align: 'right',
                render: (r) => <span className="tabular-nums">{rate(r.successRatePercent)}</span>
              },
              {
                key: 'revenue',
                label: 'Revenue',
                align: 'right',
                render: (r) => <MoneyAmount amount={r.revenue} size="sm" />
              },
              {
                key: 'id',
                label: 'Action',
                render: (r) => (
                  <Button
                    variant="outline"
                    density="compact"
                    aria-label={`View ${r.name}`}
                    onClick={() => onChoose(r.district)}
                  >
                    View
                  </Button>
                )
              }
            ]}
          />
        )}
      </div>
    </SurfaceCard>
  );
}

/** The dispatcher's couriers in the period: what each delivered and failed. */
export function CourierResults({ from, to }: PeriodProps) {
  const userId = useAuthStore((state) => state.user?.id);
  const results = useQuery({
    queryKey: ['analytics-courier-results', userId, from, to],
    queryFn: ({ signal }) => analyticsAiApi.getCourierResults(from, to, signal),
    refetchInterval: 60_000,
    retry: false
  });

  return (
    <SurfaceCard density="compact" className="rounded-xl shadow-sm">
      <div className="space-y-3 p-2">
        <h2 className="text-base font-semibold">Couriers</h2>
        {results.isError && (
          <StatusBanner tone="danger" title="Courier results could not be loaded">
            {apiErrorMessage(results.error, 'Check your connection and retry.')}
          </StatusBanner>
        )}
        {results.isPending ? (
          <p role="status">Loading couriers…</p>
        ) : (
          <HighDensityDataGrid
            density="compact"
            label="Results per courier"
            filterPlaceholder="Search couriers"
            emptyMessage="No couriers yet"
            rows={(results.data?.couriers ?? []).map((row) => ({ ...row, id: row.courierId }))}
            columns={[
              { key: 'courierName', label: 'Courier' },
              { key: 'delivered', label: 'Delivered', align: 'right' },
              { key: 'failed', label: 'Failed', align: 'right' },
              {
                key: 'successRatePercent',
                label: 'Success rate',
                align: 'right',
                render: (r) => <span className="tabular-nums">{rate(r.successRatePercent)}</span>
              }
            ]}
          />
        )}
      </div>
    </SurfaceCard>
  );
}
