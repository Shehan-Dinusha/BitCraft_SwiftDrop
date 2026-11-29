import { useEffect, useState, type ReactNode } from 'react';
import { Button } from '@/design-system/primitives/Button';
import { Field } from '@/design-system/primitives/Field';
import { Modal } from '@/design-system/primitives/Modal';
import { MoneyAmount } from '@/design-system/components/MoneyAmount/MoneyAmount';
import { cashTime, lkr } from '@/features/cash/cashDisplay';
import { districtLabel } from '@/features/profile/profileFormat';
import { apiErrorMessage } from '@/services/api/apiErrorMessage';
import {
  cashApi,
  type CashDepositResponse,
  type CashEntryResponse,
  type CashHandoverResponse
} from '@/services/api/cashApi';

export interface DialogProps {
  onClose: () => void;
  onDone: (message: string) => void;
}

/** A small form in a modal: one submit at a time, the error stays next to the fields. */
export function FormDialog({
  title,
  submitLabel,
  onClose,
  onSubmit,
  disabled = false,
  children
}: {
  title: string;
  submitLabel: string;
  onClose: () => void;
  onSubmit: () => Promise<void>;
  disabled?: boolean;
  children: ReactNode;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const close = () => {
    if (!busy) onClose();
  };
  return (
    <Modal open onClose={close} title={title}>
      <form
        className="space-y-4"
        onSubmit={(event) => {
          event.preventDefault();
          if (busy || disabled) return;
          setBusy(true);
          setError('');
          onSubmit().catch((err: unknown) => {
            setError(apiErrorMessage(err, 'This could not be saved.'));
            setBusy(false);
          });
        }}
      >
        {children}
        {error && (
          <p role="alert" className="text-body text-status-danger-fg">
            {error}
          </p>
        )}
        <div className="flex justify-end gap-2">
          <Button type="button" variant="outline" disabled={busy} onClick={close}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" loading={busy} disabled={disabled}>
            {submitLabel}
          </Button>
        </div>
      </form>
    </Modal>
  );
}

export function ParcelsDialog({
  handover,
  onClose
}: {
  handover: CashHandoverResponse;
  onClose: () => void;
}) {
  const [entries, setEntries] = useState<CashEntryResponse[] | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let current = true;
    cashApi
      .handoverEntries(handover.handoverId)
      .then((loaded) => {
        if (current) setEntries(loaded);
      })
      .catch((err: unknown) => {
        if (current) setError(apiErrorMessage(err, 'The parcels could not be loaded.'));
      });
    return () => {
      current = false;
    };
  }, [handover.handoverId]);
  return (
    <Modal open onClose={onClose} title={`Parcels of ${handover.courierName ?? 'the courier'}`}>
      {error ? (
        <p role="alert" className="text-body text-status-danger-fg">
          {error}
        </p>
      ) : entries ? (
        <EntryList entries={entries} />
      ) : (
        <p role="status">Loading parcels…</p>
      )}
    </Modal>
  );
}

export function EntryList({ entries }: { entries: CashEntryResponse[] }) {
  return (
    <ul className="divide-y divide-border-subtle rounded-lg border border-border-subtle bg-card">
      {entries.map((entry) => (
        <li key={entry.entryId} className="flex items-center justify-between gap-3 px-3 py-2">
          <div className="min-w-0">
            <p className="font-mono text-body-strong tabular-nums text-primary">
              {entry.trackingNumber}
            </p>
            <p className="break-words text-caption text-secondary">
              {entry.note ? `${entry.note} · ` : ''}
              {cashTime(entry.recordedAt)}
            </p>
          </div>
          <MoneyAmount amount={entry.amount} currency={entry.currency} size="sm" />
        </li>
      ))}
    </ul>
  );
}

export function ConfirmDepositDialog({
  deposit,
  onClose,
  onDone
}: DialogProps & { deposit: CashDepositResponse }) {
  return (
    <FormDialog
      title="Confirm deposit"
      submitLabel="Confirm"
      onClose={onClose}
      onSubmit={async () => {
        await cashApi.confirmDeposit(deposit.depositId);
        onDone('Deposit confirmed');
      }}
    >
      <p className="text-body text-primary">
        {lkr(deposit.amount)} from {districtLabel(deposit.district)}, slip {deposit.reference}, has
        reached the bank.
      </p>
    </FormDialog>
  );
}

export function RejectDepositDialog({
  deposit,
  onClose,
  onDone
}: DialogProps & { deposit: CashDepositResponse }) {
  const [reason, setReason] = useState('');
  return (
    <FormDialog
      title="Reject deposit"
      submitLabel="Reject"
      disabled={!reason.trim()}
      onClose={onClose}
      onSubmit={async () => {
        await cashApi.rejectDeposit(deposit.depositId, reason.trim());
        onDone('Deposit rejected. The cash is back at the hub.');
      }}
    >
      <p className="text-body text-primary">
        {lkr(deposit.amount)}, slip {deposit.reference}
      </p>
      <Field
        label="Reason"
        autoFocus
        required
        maxLength={256}
        value={reason}
        onChange={(e) => setReason(e.target.value)}
      />
    </FormDialog>
  );
}

/** Confirm and Reject for a deposit an admin has not reviewed yet. */
export function DepositReviewButtons({
  deposit,
  onReview
}: {
  deposit: CashDepositResponse;
  onReview: (kind: 'confirm' | 'reject', deposit: CashDepositResponse) => void;
}) {
  if (deposit.status !== 'SUBMITTED') return <>—</>;
  return (
    <div className="flex gap-2">
      <Button variant="primary" onClick={() => onReview('confirm', deposit)}>
        Confirm
      </Button>
      <Button variant="outline" onClick={() => onReview('reject', deposit)}>
        Reject
      </Button>
    </div>
  );
}
