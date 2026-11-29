import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { Button } from '@/design-system/primitives/Button';
import { ChoiceChip } from '@/design-system/components/ChoiceChip/ChoiceChip';
import { HighDensityDataGrid } from '@/design-system/components/HighDensityDataGrid/HighDensityDataGrid';
import { MoneyAmount } from '@/design-system/components/MoneyAmount/MoneyAmount';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { cashTime, lkr, unbankedAge } from '@/features/cash/cashDisplay';
import { districtLabel } from '@/features/profile/profileFormat';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import {
  cashApi,
  type CashDepositResponse,
  type CashOverviewDistrict
} from '@/services/api/cashApi';
import { useAuthStore } from '@/store/useAuthStore';
import { colomboToday } from '@/utils/colomboDate';
import { MoneyTile } from '../RevenueReport';
import { ConfirmDepositDialog, DepositReviewButtons, RejectDepositDialog } from './CashDialogs';

const PERIODS = [
  { days: 1, label: 'Today' },
  { days: 7, label: 'Last 7 days' },
  { days: 30, label: 'Last 30 days' }
] as const;

function period(days: number) {
  const to = colomboToday();
  const start = new Date(`${to}T00:00:00Z`);
  start.setUTCDate(start.getUTCDate() - days + 1);
  return { from: start.toISOString().slice(0, 10), to };
}

const sum = (rows: CashOverviewDistrict[], pick: (row: CashOverviewDistrict) => number) =>
  rows.reduce((total, row) => total + pick(row), 0);

const money = (amount: number) => <MoneyAmount amount={amount} size="sm" />;

/**
 * The system admin's cash: what waits for their confirmation and where each district's money
 * is. The courier-level detail is one click away, per district, read-only.
 */
export function CashOverview() {
  const userId = useAuthStore((s) => s.user?.id);
  const [days, setDays] = useState<number>(7);
  const [review, setReview] = useState<{
    kind: 'confirm' | 'reject';
    deposit: CashDepositResponse;
  } | null>(null);
  const [message, setMessage] = useState('');
  const { from, to } = period(days);
  const overview = useQuery({
    queryKey: ['cash-overview', userId, from, to],
    queryFn: () => cashApi.overview(from, to),
    refetchInterval: 60_000,
    retry: false
  });
  const data = overview.data;
  const periodLabel = PERIODS.find((p) => p.days === days)?.label ?? '';

  const done = (text: string) => {
    setReview(null);
    setMessage(text);
    void overview.refetch();
  };

  return (
    <main className="space-y-6 p-4 md:p-6" data-density="compact">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p className="text-label text-secondary">All districts</p>
          <h1 className="text-h1 text-primary">Cash</h1>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <div className="flex gap-1" role="group" aria-label="Period">
            {PERIODS.map((p) => (
              <ChoiceChip key={p.days} selected={days === p.days} onClick={() => setDays(p.days)}>
                {p.label}
              </ChoiceChip>
            ))}
          </div>
          <Button
            variant="outline"
            disabled={overview.isFetching}
            onClick={() => void overview.refetch()}
          >
            Refresh
          </Button>
        </div>
      </header>

      {overview.isError && (
        <StatusBanner tone="danger" title="Cash">
          {apiErrorMessage(overview.error, 'The cash could not be loaded.')}
        </StatusBanner>
      )}
      {message && <StatusBanner tone="success" title={message} onDismiss={() => setMessage('')} />}
      {overview.isPending && <p role="status">Loading cash…</p>}

      {data && (
        <>
          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <MoneyTile
              label="To confirm"
              amount={data.toConfirm.reduce((total, d) => total + d.amount, 0)}
              detail={`${data.toConfirm.length} deposit${data.toConfirm.length === 1 ? '' : 's'}`}
            />
            <MoneyTile
              label="Not banked yet"
              amount={sum(data.districts, (d) => d.withCouriers + d.toCount + d.atHub)}
              detail={`Couriers ${lkr(sum(data.districts, (d) => d.withCouriers))} · hubs ${lkr(
                sum(data.districts, (d) => d.toCount + d.atHub)
              )}`}
            />
            <MoneyTile
              label="Banked"
              amount={sum(data.districts, (d) => d.banked)}
              detail={periodLabel}
            />
            <MoneyTile
              label="Shortages"
              amount={sum(data.districts, (d) => d.shortage)}
              detail={periodLabel}
            />
          </div>

          <section aria-labelledby="to-confirm-heading" className="space-y-3">
            <h2 id="to-confirm-heading" className="text-h3 text-primary">
              Deposits to confirm
            </h2>
            <HighDensityDataGrid
              density="compact"
              label="Deposits to confirm"
              searchable={data.toConfirm.length > 5}
              filterPlaceholder="Search slip numbers"
              emptyMessage="No deposits to confirm"
              rows={data.toConfirm.map((row) => ({ ...row, id: row.depositId }))}
              columns={[
                { key: 'reference', label: 'Bank slip' },
                {
                  key: 'district',
                  label: 'District',
                  render: (r) => districtLabel(r.district)
                },
                { key: 'depositedAt', label: 'Deposited', render: (r) => cashTime(r.depositedAt) },
                { key: 'amount', label: 'Amount', align: 'right', render: (r) => money(r.amount) },
                {
                  key: 'id',
                  label: 'Action',
                  render: (r) => (
                    <DepositReviewButtons
                      deposit={r}
                      onReview={(kind, deposit) => setReview({ kind, deposit })}
                    />
                  )
                }
              ]}
            />
          </section>

          <section aria-labelledby="districts-heading" className="space-y-3">
            <h2 id="districts-heading" className="text-h3 text-primary">
              Districts
            </h2>
            <HighDensityDataGrid
              density="compact"
              label="Cash per district"
              filterPlaceholder="Search districts"
              emptyMessage="No cash in any district"
              rows={data.districts.map((row) => ({
                ...row,
                id: row.district,
                name: districtLabel(row.district)
              }))}
              columns={[
                { key: 'name', label: 'District' },
                {
                  key: 'withCouriers',
                  label: 'With couriers',
                  align: 'right',
                  render: (r) => money(r.withCouriers)
                },
                {
                  key: 'toCount',
                  label: 'To count',
                  align: 'right',
                  render: (r) => money(r.toCount)
                },
                { key: 'atHub', label: 'At hub', align: 'right', render: (r) => money(r.atHub) },
                {
                  key: 'toConfirm',
                  label: 'To confirm',
                  align: 'right',
                  render: (r) => money(r.toConfirm)
                },
                { key: 'banked', label: 'Banked', align: 'right', render: (r) => money(r.banked) },
                {
                  key: 'shortage',
                  label: 'Shortages',
                  align: 'right',
                  render: (r) => money(r.shortage)
                },
                {
                  key: 'oldestUnbankedAt',
                  label: 'Oldest unbanked',
                  render: (r) => {
                    const age = unbankedAge(r.oldestUnbankedAt);
                    if (!age) return '—';
                    return (
                      <span
                        className={
                          age.stale
                            ? 'font-semibold tabular-nums text-status-warning-fg'
                            : 'tabular-nums'
                        }
                      >
                        {age.label}
                      </span>
                    );
                  }
                },
                {
                  key: 'id',
                  label: 'Action',
                  render: (r) => (
                    <Link
                      to={`/ops/cash?district=${r.district}`}
                      className="text-label text-brand-primary hover:underline"
                      aria-label={`Open ${r.name}`}
                    >
                      Open
                    </Link>
                  )
                }
              ]}
            />
          </section>
        </>
      )}

      {review?.kind === 'confirm' && (
        <ConfirmDepositDialog
          deposit={review.deposit}
          onClose={() => setReview(null)}
          onDone={done}
        />
      )}
      {review?.kind === 'reject' && (
        <RejectDepositDialog
          deposit={review.deposit}
          onClose={() => setReview(null)}
          onDone={done}
        />
      )}
    </main>
  );
}
