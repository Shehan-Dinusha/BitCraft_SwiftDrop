import type { ReactNode } from 'react';
import { Navigate } from 'react-router-dom';
import { useMerchantApproval } from '../useMerchantApproval';

/**
 * A merchant page whose APIs need an approved business. Before approval (or if the status can't be
 * read) it sends the merchant to the dashboard, which explains where their application stands.
 */
export function MerchantApprovedRoute({ children }: { children: ReactNode }) {
  const { approved, loading } = useMerchantApproval();
  if (loading) {
    return (
      <main className="p-4 md:p-6" data-density="compact">
        <p role="status" className="py-12 text-center text-sm text-secondary">
          Loading…
        </p>
      </main>
    );
  }
  return approved ? <>{children}</> : <Navigate to="/merchant" replace />;
}
