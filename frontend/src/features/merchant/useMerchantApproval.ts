import { useQuery } from '@tanstack/react-query';
import { merchantApi, type MerchantApprovalResponse } from '@/services/api/merchantApi';

/** Shared by the sidebar, the approved-only routes and the dashboard, which seeds it when it loads. */
export const MY_APPLICATION_KEY = ['merchant', 'my-application'] as const;

/** Shown on the menu items a merchant can't use yet. */
export const NEEDS_APPROVAL = 'Available after your business is approved';

/**
 * The signed-in merchant's application. `approved` is undefined while it loads (or if it can't be
 * loaded), so an approved merchant's menu never flickers to disabled; the routes still wait for it.
 */
export function useMerchantApproval(enabled = true) {
  const query = useQuery<MerchantApprovalResponse | null>({
    queryKey: MY_APPLICATION_KEY,
    queryFn: merchantApi.myApplication,
    enabled,
    staleTime: 60_000
  });
  const approved = query.isSuccess ? query.data?.status === 'APPROVED' : undefined;
  return { application: query.data, approved, loading: query.isLoading, failed: query.isError };
}
