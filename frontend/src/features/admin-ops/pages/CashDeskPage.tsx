import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { ChevronLeft } from 'lucide-react';
import { useAuthStore } from '@/store/useAuthStore';
import { Button } from '@/design-system/primitives/Button';
import { Field } from '@/design-system/primitives/Field';
import { CashState } from '@/design-system/components/CashState/CashState';
import { HighDensityDataGrid } from '@/design-system/components/HighDensityDataGrid/HighDensityDataGrid';
import { MoneyAmount } from '@/design-system/components/MoneyAmount/MoneyAmount';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { Tabs } from '@/design-system/components/Tabs/Tabs';
import { cashTime, handoverState, lkr, parseAmount } from '@/features/cash/cashDisplay';
import { districtLabel } from '@/features/profile/profileFormat';
import { SRI_LANKAN_DISTRICTS } from '@/services/api/authApi';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import {
  cashApi,
  type CashDepositResponse,
  type CashDeskResponse,
  type CashHandoverResponse,
  type SriLankanDistrict
} from '@/services/api/cashApi';
import { CashOverview } from '../components/cash/CashOverview';
import {
  ConfirmDepositDialog,
  DepositReviewButtons,
  EntryList,
  FormDialog,
  ParcelsDialog,
  RejectDepositDialog,
  type DialogProps
} from '../components/cash/CashDialogs';

type TabId = 'count' | 'couriers' | 'hub' | 'deposits';
const TAB_IDS: TabId[] = ['count', 'couriers', 'hub', 'deposits'];

type Dialog =
  | { kind: 'count'; handover: CashHandoverResponse }
  | { kind: 'parcels'; handover: CashHandoverResponse }
  | { kind: 'deposit'; amount: number }
  | { kind: 'refund' }
  | { kind: 'confirm'; deposit: CashDepositResponse }
  | { kind: 'reject'; deposit: CashDepositResponse };

const DEPOSIT_LABEL: Record<CashDepositResponse['status'], string> = {
  SUBMITTED: 'To confirm',
  CONFIRMED: 'Confirmed',
  REJECTED: 'Rejected'
};

/**
 * Cash at /ops/cash. A dispatcher counts and banks their own district's cash here. A system admin
 * gets the overview of every district (`CashOverview`) and, with `?district=`, one district's
 * desk read-only: they confirm deposits but never count or bank.
 */
export function CashDeskPage() {
  const role = useAuthStore((s) => s.user?.role);
  const [params] = useSearchParams();
  const requested = params.get('district') as SriLankanDistrict | null;
  if (role === 'SYSTEM_ADMIN') {
    return requested && SRI_LANKAN_DISTRICTS.includes(requested) ? (
      <DistrictCashDesk district={requested} />
    ) : (
      <CashOverview />
    );
  }
  if (role === 'DISPATCHER') return <DistrictCashDesk />;
  return (
    <main className="p-6">
      <StatusBanner tone="warning" title="Operations access required" />
    </main>
  );
}

/** One hub's cash, one tab per job. Without `district` it is the dispatcher's own hub. */
function DistrictCashDesk({ district }: { district?: SriLankanDistrict }) {
  const ownDistrict = useAuthStore((s) => s.user?.district);
  const isAdmin = district !== undefined;
  const [params, setParams] = useSearchParams();
  const requestedTab = params.get('tab') as TabId | null;
  const tab: TabId = requestedTab && TAB_IDS.includes(requestedTab) ? requestedTab : 'count';
  const [desk, setDesk] = useState<CashDeskResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const latestLoad = useRef(0);

  const load = useCallback(async () => {
    const request = ++latestLoad.current;
    setLoading(true);
    try {
      const loaded = await cashApi.desk(district);
      if (request !== latestLoad.current) return;
      setDesk(loaded);
      setError('');
    } catch (err) {
      if (request !== latestLoad.current) return;
      setDesk(null);
      setError(apiErrorMessage(err, 'The cash could not be loaded.'));
    } finally {
      if (request === latestLoad.current) setLoading(false);
    }
  }, [district]);

  useEffect(() => {
    void load();
  }, [load]);

  const done = (text: string) => {
    setDialog(null);
    setMessage(text);
    void load();
  };

  const changeTab = (id: string) => {
    const next = new URLSearchParams(params);
    next.set('tab', id);
    setParams(next, { replace: true });
  };

  const toConfirm = desk?.deposits.filter((deposit) => deposit.status === 'SUBMITTED').length;
  const money = (amount: number) => <MoneyAmount amount={amount} size="sm" />;

  return (
    <main className="space-y-4 p-4 md:p-6" data-density="compact">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          {isAdmin && (
            <Link
              to="/ops/cash"
              className="inline-flex items-center gap-1 text-label text-brand-primary hover:underline"
            >
              <ChevronLeft size={16} aria-hidden />
              All districts
            </Link>
          )}
          <p className="text-label text-secondary">
            {districtLabel(district ?? ownDistrict)} district
          </p>
          <h1 className="text-h1 text-primary">Cash</h1>
        </div>
        <Button variant="outline" disabled={loading} onClick={() => void load()}>
          Refresh
        </Button>
      </header>

      {error && (
        <StatusBanner tone="danger" title="Cash" onDismiss={() => setError('')}>
          {error}
        </StatusBanner>
      )}
      {message && <StatusBanner tone="success" title={message} onDismiss={() => setMessage('')} />}

      <Tabs
        aria-label="Cash"
        value={tab}
        onChange={changeTab}
        tabs={[
          { id: 'count', label: 'To count', count: desk?.toCount.length },
          { id: 'couriers', label: 'With couriers', count: desk?.withCouriers.length },
          { id: 'hub', label: 'At the hub', count: desk?.atHub.length },
          { id: 'deposits', label: 'Deposits', count: toConfirm }
        ]}
      />

      {!desk ? (
        loading && <p role="status">Loading cash…</p>
      ) : tab === 'count' ? (
        <HighDensityDataGrid
          density="compact"
          label="Handovers to count"
          filterPlaceholder="Search couriers"
          emptyMessage="Nothing to count"
          rows={desk.toCount.map((row) => ({ ...row, id: row.handoverId }))}
          columns={[
            { key: 'courierName', label: 'Courier' },
            { key: 'submittedAt', label: 'Submitted', render: (r) => cashTime(r.submittedAt) },
            {
              key: 'expectedAmount',
              label: 'Expected',
              align: 'right',
              render: (r) => money(r.expectedAmount)
            },
            {
              key: 'id',
              label: 'Action',
              render: (r) => (
                <div className="flex gap-2">
                  <Button
                    variant="outline"
                    onClick={() => setDialog({ kind: 'parcels', handover: r })}
                  >
                    Parcels
                  </Button>
                  {!isAdmin && (
                    <Button
                      variant="primary"
                      onClick={() => setDialog({ kind: 'count', handover: r })}
                    >
                      Count
                    </Button>
                  )}
                </div>
              )
            }
          ]}
        />
      ) : tab === 'couriers' ? (
        <HighDensityDataGrid
          density="compact"
          label="Cash with couriers"
          filterPlaceholder="Search couriers"
          emptyMessage="No courier holds cash"
          rows={desk.withCouriers.map((row) => ({ ...row, id: row.courierId }))}
          columns={[
            { key: 'courierName', label: 'Courier' },
            { key: 'parcels', label: 'Parcels', align: 'right' },
            { key: 'since', label: 'Oldest', render: (r) => cashTime(r.since) },
            { key: 'amount', label: 'Cash', align: 'right', render: (r) => money(r.amount) }
          ]}
        />
      ) : tab === 'hub' ? (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border-subtle bg-card p-4">
            <div>
              <h2 className="text-label text-secondary">Cash at the hub</h2>
              <MoneyAmount amount={desk.hubCash} size="lg" />
            </div>
            {!isAdmin && (
              <div className="flex flex-wrap gap-2">
                <Button variant="outline" onClick={() => setDialog({ kind: 'refund' })}>
                  Refund a fee
                </Button>
                <Button
                  variant="primary"
                  disabled={desk.hubCash <= 0}
                  onClick={() => setDialog({ kind: 'deposit', amount: desk.hubCash })}
                >
                  Deposit
                </Button>
              </div>
            )}
          </div>
          <HighDensityDataGrid
            density="compact"
            label="Counted handovers at the hub"
            filterPlaceholder="Search couriers"
            emptyMessage="No counted cash at the hub"
            rows={desk.atHub.map((row) => ({ ...row, id: row.handoverId }))}
            columns={[
              { key: 'courierName', label: 'Courier' },
              { key: 'countedAt', label: 'Counted', render: (r) => cashTime(r.countedAt) },
              {
                key: 'countedAmount',
                label: 'Amount',
                align: 'right',
                render: (r) => money(r.countedAmount ?? 0)
              },
              {
                key: 'status',
                label: 'Result',
                render: (r) => <CashState {...handoverState(r)} />
              },
              { key: 'note', label: 'Note', render: (r) => r.note ?? '—' },
              {
                key: 'id',
                label: 'Action',
                render: (r) => (
                  <Button
                    variant="outline"
                    onClick={() => setDialog({ kind: 'parcels', handover: r })}
                  >
                    Parcels
                  </Button>
                )
              }
            ]}
          />
          {desk.refunds.length > 0 && (
            <section className="space-y-2">
              <h2 className="text-h3 text-primary">Refunds paid</h2>
              <EntryList entries={desk.refunds} />
            </section>
          )}
        </div>
      ) : (
        <HighDensityDataGrid
          density="compact"
          label="Deposits"
          filterPlaceholder="Search slip numbers"
          emptyMessage="No deposits yet"
          rows={desk.deposits.map((row) => ({ ...row, id: row.depositId }))}
          columns={[
            { key: 'reference', label: 'Bank slip' },
            { key: 'depositedAt', label: 'Deposited', render: (r) => cashTime(r.depositedAt) },
            { key: 'amount', label: 'Amount', align: 'right', render: (r) => money(r.amount) },
            { key: 'status', label: 'Status', render: (r) => DEPOSIT_LABEL[r.status] },
            { key: 'reviewNote', label: 'Note', render: (r) => r.reviewNote ?? '—' },
            ...(isAdmin
              ? [
                  {
                    key: 'id' as const,
                    label: 'Action',
                    render: (r: CashDepositResponse & { id: string }) => (
                      <DepositReviewButtons
                        deposit={r}
                        onReview={(kind, deposit) => setDialog({ kind, deposit })}
                      />
                    )
                  }
                ]
              : [])
          ]}
        />
      )}

      {dialog?.kind === 'count' && (
        <CountDialog
          key={dialog.handover.handoverId}
          handover={dialog.handover}
          onClose={() => setDialog(null)}
          onDone={done}
        />
      )}
      {dialog?.kind === 'parcels' && (
        <ParcelsDialog
          key={dialog.handover.handoverId}
          handover={dialog.handover}
          onClose={() => setDialog(null)}
        />
      )}
      {dialog?.kind === 'deposit' && (
        <DepositDialog amount={dialog.amount} onClose={() => setDialog(null)} onDone={done} />
      )}
      {dialog?.kind === 'refund' && <RefundDialog onClose={() => setDialog(null)} onDone={done} />}
      {dialog?.kind === 'confirm' && (
        <ConfirmDepositDialog
          deposit={dialog.deposit}
          onClose={() => setDialog(null)}
          onDone={done}
        />
      )}
      {dialog?.kind === 'reject' && (
        <RejectDepositDialog
          deposit={dialog.deposit}
          onClose={() => setDialog(null)}
          onDone={done}
        />
      )}
    </main>
  );
}

function CountDialog({
  handover,
  onClose,
  onDone
}: DialogProps & { handover: CashHandoverResponse }) {
  const [amount, setAmount] = useState('');
  const [note, setNote] = useState('');
  const counted = parseAmount(amount);
  const difference = counted === null ? 0 : counted - handover.expectedAmount;
  const differs = counted !== null && Math.abs(difference) >= 0.005;
  return (
    <FormDialog
      title={`Count cash from ${handover.courierName ?? 'the courier'}`}
      submitLabel="Save count"
      disabled={counted === null || (differs && !note.trim())}
      onClose={onClose}
      onSubmit={async () => {
        await cashApi.count(handover.handoverId, {
          countedAmount: counted ?? 0,
          note: differs ? note.trim() : undefined
        });
        onDone('Count saved');
      }}
    >
      <p className="text-body text-primary">Expected {lkr(handover.expectedAmount)}</p>
      <Field
        label="Amount counted (LKR)"
        inputMode="decimal"
        autoFocus
        required
        value={amount}
        onChange={(e) => setAmount(e.target.value)}
        error={amount && counted === null ? 'Enter an amount, at most 2 decimals' : undefined}
      />
      {differs && (
        <>
          <p className="text-body-strong text-status-warning-fg">
            {difference < 0 ? 'Short by' : 'Over by'} {lkr(Math.abs(difference))}
          </p>
          <Field
            label="Why it differs"
            required
            maxLength={256}
            value={note}
            onChange={(e) => setNote(e.target.value)}
          />
        </>
      )}
    </FormDialog>
  );
}

function DepositDialog({ amount, onClose, onDone }: DialogProps & { amount: number }) {
  const [reference, setReference] = useState('');
  return (
    <FormDialog
      title="Deposit the hub's cash"
      submitLabel="Save deposit"
      disabled={!reference.trim()}
      onClose={onClose}
      onSubmit={async () => {
        await cashApi.deposit({ amount, reference: reference.trim() });
        onDone('Deposit saved. An admin confirms it.');
      }}
    >
      <p className="text-body text-primary">You banked {lkr(amount)}.</p>
      <Field
        label="Bank slip number"
        autoFocus
        required
        maxLength={64}
        value={reference}
        onChange={(e) => setReference(e.target.value)}
      />
    </FormDialog>
  );
}

function RefundDialog({ onClose, onDone }: DialogProps) {
  const [trackingNumber, setTrackingNumber] = useState('');
  const [reason, setReason] = useState('');
  return (
    <FormDialog
      title="Refund a delivery fee"
      submitLabel="Refund"
      disabled={!trackingNumber.trim() || !reason.trim()}
      onClose={onClose}
      onSubmit={async () => {
        const entry = await cashApi.refund(trackingNumber.trim(), reason.trim());
        onDone(`${lkr(entry.amount)} refunded. Give it to the sender.`);
      }}
    >
      <p className="text-body text-primary">Only for a parcel SwiftDrop lost or damaged.</p>
      <Field
        label="Tracking number"
        autoFocus
        required
        maxLength={32}
        value={trackingNumber}
        onChange={(e) => setTrackingNumber(e.target.value)}
      />
      <Field
        label="What happened"
        required
        maxLength={256}
        value={reason}
        onChange={(e) => setReason(e.target.value)}
      />
    </FormDialog>
  );
}
