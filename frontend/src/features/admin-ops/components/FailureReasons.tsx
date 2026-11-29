import { useQuery } from '@tanstack/react-query';
import { StatusBanner, SurfaceCard } from '@/design-system';
import { analyticsAiApi } from '@/services/api/analyticsAiApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import type { SriLankanDistrict } from '@/services/api/dispatchApi';
import type { components } from '@/types/generated/analytics-ai-service';
import { useAuthStore } from '@/store/useAuthStore';

type FailureCause = components['schemas']['FailureCause'];

export const FAILURE_CAUSE_LABEL: Record<FailureCause, string> = {
  RECIPIENT_UNAVAILABLE: 'Recipient not available',
  WRONG_ADDRESS: 'Wrong address',
  REFUSED: 'Refused',
  NO_ACCESS: 'No access',
  LOST_OR_DAMAGED: 'Lost or damaged',
  WEATHER: 'Weather',
  OTHER: 'Other',
  NOT_RECORDED: 'No reason given'
};

/** Why parcels were not delivered in the period: the Failed total, by cause, most first. */
export function FailureReasons({
  from,
  to,
  district
}: {
  from: string;
  to: string;
  district?: SriLankanDistrict;
}) {
  const userId = useAuthStore((state) => state.user?.id);
  const report = useQuery({
    queryKey: ['analytics-failures', userId, district ?? 'all', from, to],
    queryFn: ({ signal }) => analyticsAiApi.getFailureReasons(from, to, district, signal),
    refetchInterval: 60_000,
    retry: false
  });
  const data = report.data;
  const most = Math.max(1, ...(data?.causes ?? []).map((cause) => cause.failed));

  return (
    <SurfaceCard density="compact" className="rounded-xl shadow-sm">
      <div className="space-y-4 p-2">
        <h2 className="text-base font-semibold">Why deliveries failed</h2>
        {report.isError && (
          <StatusBanner tone="danger" title="Failure reasons could not be loaded">
            {apiErrorMessage(report.error, 'Check your connection and retry.')}
          </StatusBanner>
        )}
        {report.isPending && <p role="status">Loading failure reasons…</p>}
        {data &&
          (data.failed === 0 ? (
            <p className="py-6 text-center text-body text-secondary">
              No failed deliveries in this period
            </p>
          ) : (
            <ul className="space-y-3" aria-label="Failed deliveries by cause">
              {data.causes.map(({ cause, failed }) => {
                const share = Math.round((failed / data.failed) * 100);
                return (
                  <li
                    key={cause}
                    className="grid grid-cols-[minmax(8rem,11rem)_1fr_auto] items-center gap-3 text-sm"
                    title={`${FAILURE_CAUSE_LABEL[cause]}: ${failed} (${share}%)`}
                  >
                    <span className="text-primary">{FAILURE_CAUSE_LABEL[cause]}</span>
                    <span className="h-3 overflow-hidden rounded bg-canvas" aria-hidden>
                      <span
                        className="block h-full rounded bg-brand-primary"
                        style={{ width: `${(failed / most) * 100}%` }}
                      />
                    </span>
                    <span className="whitespace-nowrap text-right tabular-nums text-primary">
                      {failed}
                      <span className="ml-2 text-xs text-secondary">{share}%</span>
                    </span>
                  </li>
                );
              })}
            </ul>
          ))}
      </div>
    </SurfaceCard>
  );
}
