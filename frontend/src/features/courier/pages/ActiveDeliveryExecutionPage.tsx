import { useEffect, useState, useCallback, useMemo } from 'react';
import { useParams, useSearchParams, useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/store/useAuthStore';
import { deliveryApi } from '@/services/api/deliveryApi';
import { parseApiError } from '@/services/api/apiError';
import type {
  CourierJobResponse,
  DeliverySessionResponse,
  DeliveryState,
  DeliveryFailureReason
} from '@/services/api/deliveryApi';
import { goesViaHub, isFinished } from '@/types/fsm';
import { failureReasons, failureTarget, failureTitle } from '@/utils/failureReasons';
import { DeliveryProgressStepper } from '@/design-system/components/DeliveryProgressStepper/DeliveryProgressStepper';
import { SurfaceCard } from '@/design-system/components/SurfaceCard/SurfaceCard';
import { Button } from '@/design-system/primitives/Button';
import { StatusBanner } from '@/design-system/components/StatusBanner/StatusBanner';
import { SlideToTransitionBar } from '@/design-system/components/SlideToTransitionBar/SlideToTransitionBar';
import { FsmStatusBadge } from '@/design-system/components/FsmStatusBadge/FsmStatusBadge';
import { cn } from '@/utils/cn';
import { JobDetailsCard } from '../components/JobDetailsCard';
import { OneTapStateTransitionCard } from '../components/OneTapStateTransitionCard';
import { ProofOfDeliveryPanel } from '@/features/proof-of-delivery/ProofOfDeliveryPanel';
import { courierStep, type CourierStepIcon } from '../components/courierStep';
import { ProofOfDeliveryCaptureModal } from '../components/ProofOfDeliveryCaptureModal';
import { DeliveryFailureReportModal } from '../components/DeliveryFailureReportModal';
import {
  ArrowLeft,
  RefreshCw,
  Package,
  AlertTriangle,
  PackageCheck,
  Truck,
  MapPin,
  Warehouse,
  CheckCircle2
} from 'lucide-react';

const STEP_ICON: Record<CourierStepIcon, typeof Truck> = {
  pickup: PackageCheck,
  trip: Truck,
  arrive: MapPin,
  hub: Warehouse,
  collect: PackageCheck,
  done: CheckCircle2
};

const STEP_SAVED: Partial<Record<DeliveryState, string>> = {
  ATTEMPT_FAILED: 'Recorded. Bring the parcel to your hub.',
  HELD_AT_HUB: 'Handed in at the hub.',
  OUT_FOR_RETURN: 'Collected. Bring it back to the sender.',
  RETURN_AT_HUB: 'Handed back at the hub.',
  RETURNED: 'Returned to the sender.',
  FAILED: 'Recorded.'
};
/** Steps that end this courier's part: from then on the parcel is not theirs to read. */
const HAND_IN: DeliveryState[] = ['AT_ORIGIN_HUB', 'HELD_AT_HUB', 'RETURN_AT_HUB'];

export function ActiveDeliveryExecutionPage() {
  const { id } = useParams<{ id?: string }>();
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const user = useAuthStore((s) => s.user);
  const courierId = user?.id ?? '';

  const orderIdParam = searchParams.get('orderId');
  const deliveryIdParam = id || searchParams.get('deliveryId');

  const [session, setSession] = useState<DeliverySessionResponse | null>(null);
  const [allDeliveries, setAllDeliveries] = useState<DeliverySessionResponse[]>([]);
  const [job, setJob] = useState<CourierJobResponse | null>(null);
  const [jobError, setJobError] = useState<string | null>(null);
  // The step the ticked box belongs to, so a tick never carries over to another job or amount.
  const [confirmedCash, setConfirmedCash] = useState<string | null>(null);
  // The trip the photo belongs to: one of an earlier attempt proves nothing on the next.
  const [proofFor, setProofFor] = useState<string | null>(null);
  const [handedIn, setHandedIn] = useState<string | null>(null);
  const [isPoDModalOpen, setIsPoDModalOpen] = useState(false);
  const [isFailureModalOpen, setIsFailureModalOpen] = useState(false);
  const [loading, setLoading] = useState(true);
  const [pendingState, setPendingState] = useState<DeliveryState | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [successMsg, setSuccessMsg] = useState<string | null>(null);

  // A parcel going to another district goes through both hubs; the courier's next step depends on it.
  const viaHubs = session ? goesViaHub(session) : false;
  // The one step the courier takes next: a single slide at the bottom of the screen.
  const step = useMemo(() => (session ? courierStep(session) : null), [session]);

  const proofKey = `${session?.deliveryId}:${session?.proofSince ?? ''}`;
  const isPoDVerified = proofFor === proofKey;

  // Load delivery session
  const loadDelivery = useCallback(async () => {
    try {
      setLoading(true);
      setErrorMsg(null);
      let activeDelivery: DeliverySessionResponse | null = null;

      // Always load all today's deliveries to populate the switcher bar
      let myDeliveries: DeliverySessionResponse[] = [];
      try {
        // A parcel handed in at the hub is no longer this courier's to open.
        myDeliveries = ((await deliveryApi.getMyDeliveries('today')) || []).filter(
          (d) => d.currentState !== 'AT_ORIGIN_HUB'
        );
        setAllDeliveries(myDeliveries);
      } catch {
        myDeliveries = [];
      }

      if (deliveryIdParam) {
        activeDelivery = await deliveryApi.getDeliveryById(deliveryIdParam);
      } else if (orderIdParam) {
        activeDelivery = await deliveryApi.getDeliveryByOrderId(orderIdParam);
      } else if (myDeliveries.length > 0) {
        // Prioritize actionable/in-progress delivery so the slide-to-transition bar is immediately available
        activeDelivery =
          myDeliveries.find((d) => !isFinished(d.currentState)) || myDeliveries[0];
      } else if (courierId) {
        // Fallback: lookup current courier's active deliveries
        const courierDeliveries = await deliveryApi.getDeliveriesByCourier(courierId);
        setAllDeliveries(courierDeliveries || []);
        if (courierDeliveries && courierDeliveries.length > 0) {
          activeDelivery =
            courierDeliveries.find((d) => !isFinished(d.currentState)) || courierDeliveries[0];
        }
      }

      if (activeDelivery) {
        setSession(activeDelivery);
        setProofFor(null);
        if (activeDelivery.deliveryId) {
          try {
            const pod = await deliveryApi.getProofOfDelivery(activeDelivery.deliveryId);
            const since = activeDelivery.proofSince;
            const counts =
              !since || Boolean(pod?.verifiedAt && Date.parse(pod.verifiedAt) > Date.parse(since));
            if (pod?.verified && counts) {
              setProofFor(`${activeDelivery.deliveryId}:${since ?? ''}`);
            }
          } catch {
            // No proof yet.
          }
        }
      } else {
        setSession(null);
      }
    } catch (err: unknown) {
      const msg = err instanceof Error ? err.message : 'The delivery could not be loaded.';
      setErrorMsg(msg);
    } finally {
      setLoading(false);
    }
  }, [courierId, deliveryIdParam, orderIdParam]);

  useEffect(() => {
    loadDelivery();
  }, [loadDelivery]);

  // Addresses and cash change with each step, so they are read again once the step is saved.
  const deliveryId = session?.deliveryId;
  const currentState = session?.currentState;
  const loadJob = useCallback(
    async (isCurrent: () => boolean = () => true) => {
      if (!deliveryId) return;
      try {
        const loaded = await deliveryApi.getJob(deliveryId);
        if (!isCurrent()) return;
        setJob(loaded);
        setJobError(null);
      } catch (err: unknown) {
        if (!isCurrent()) return;
        setJob(null);
        setJobError(parseApiError(err).message ?? 'The addresses could not be loaded. Try again.');
      }
    },
    [deliveryId]
  );

  useEffect(() => {
    if (pendingState !== null || handedIn === deliveryId) return;
    let current = true;
    void loadJob(() => current);
    return () => {
      current = false;
    };
  }, [loadJob, currentState, pendingState, handedIn, deliveryId]);

  // Another job's addresses are never shown while this one's load.
  const shownJob = job?.deliveryId === deliveryId ? job : null;
  const orderCancelled = Boolean(shownJob?.cancelled);

  // Only a pickup takes money: the delivery fee, from the sender.
  const atPickup = currentState === 'ASSIGNED';
  const cashDue = (atPickup && shownJob?.feeToCollect) || 0;
  const cashKey = `${deliveryId}:${cashDue}`;
  const cashConfirmed = cashDue > 0 && confirmedCash === cashKey;
  // Until the job is loaded the amount is unknown, so the step waits for it.
  const cashBlocked = atPickup && (!shownJob || (cashDue > 0 && !cashConfirmed));
  const CASH_FIRST = 'Collect the cash and tick the box first.';

  const state = (currentState || 'CREATED') as DeliveryState;
  const reasons = failureReasons(state, viaHubs);
  const mine = Boolean(deliveryId) && handedIn !== deliveryId;
  // A finished delivery is opened from My deliveries, so the header leads back there.
  const done = Boolean(session) && isFinished(session?.currentState);

  // Handle state transition with optimistic update and rollback on 409 Conflict
  const handleTransition = async (
    targetState: DeliveryState,
    reason?: DeliveryFailureReason,
    notes?: string
  ) => {
    if (!session?.deliveryId) return;
    const takesCash = targetState === 'PICKED_UP';
    if (takesCash && cashBlocked) {
      setErrorMsg(CASH_FIRST);
      return;
    }

    // Snapshot current session for rollback
    const previousSession = { ...session };

    // 1. Optimistic update: advance local session immediately
    setPendingState(targetState);
    setErrorMsg(null);
    setSuccessMsg(null);
    setSession({
      ...session,
      currentState: targetState,
      ...(targetState === 'DELIVERED' ? { deliveredAt: new Date().toISOString() } : {}),
      ...(reason ? { failedReason: reason } : {})
    });

    try {
      const updated = await deliveryApi.transitionDelivery(session.deliveryId, {
        targetState,
        actorRole: 'COURIER',
        failureReason: reason,
        notes: notes || `Courier transitioned to ${targetState}`,
        cashCollected: takesCash && cashDue > 0 ? cashDue : undefined
      });
      setSession(updated);
      setHandedIn(HAND_IN.includes(targetState) ? (session.deliveryId ?? null) : null);
      setSuccessMsg(
        STEP_SAVED[targetState] ?? `Delivery moved to ${targetState.replace(/_/g, ' ')}!`
      );
    } catch (err: unknown) {
      // 2. Rollback on 409 Conflict or any server error
      setSession(previousSession);

      let msg = `Failed to transition to ${targetState.replace(/_/g, ' ')}`;
      if (typeof err === 'object' && err !== null && 'response' in err) {
        const axiosErr = err as {
          response?: { status?: number; data?: { message?: string; error?: string } };
        };
        const serverMsg = axiosErr.response?.data?.message || axiosErr.response?.data?.error;
        if (serverMsg) msg = serverMsg;
        // The amount may have changed since it was shown, so it is read again.
        void loadJob();
      } else if (err instanceof Error) {
        msg = err.message;
      }
      setErrorMsg(msg);
    } finally {
      setPendingState(null);
    }
  };

  return (
    <main className="mx-auto max-w-3xl space-y-5 p-4 md:p-6" data-density="touch">
      {/* Top Header Bar */}
      <header className="flex flex-col justify-between gap-3 sm:flex-row sm:items-center">
        <div className="flex items-center gap-3">
          <Button
            variant="outline"
            className="min-h-[44px] min-w-[44px] p-2"
            onClick={() => navigate(done ? '/courier/today-deliveries' : '/courier')}
            aria-label={done ? 'Back to My deliveries' : 'Back to Shift Dashboard'}
          >
            <ArrowLeft className="h-5 w-5" />
          </Button>
          <div>
            <h1 className="text-xl font-bold tracking-tight text-primary sm:text-2xl">
              {done ? 'Delivery details' : 'Active delivery'}
            </h1>
          </div>
        </div>

        <div className="flex items-center gap-2 self-start sm:self-auto">
          {session &&
            !orderCancelled &&
            mine &&
            !isFinished(session.currentState) && (
              <Button
                variant="outline"
                onClick={() => setIsFailureModalOpen(true)}
                disabled={loading || pendingState !== null}
                className="text-xs text-status-danger-fg hover:border-status-danger-border hover:bg-status-danger-bg min-h-[44px]"
              >
                <AlertTriangle className="mr-1.5 h-4 w-4 text-status-danger-fg" />
                {failureTitle(state, viaHubs)}
              </Button>
            )}

          <Button
            variant="outline"
            onClick={loadDelivery}
            disabled={loading || pendingState !== null}
            className="text-xs min-h-[44px]"
          >
            <RefreshCw className={`mr-2 h-4 w-4 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </Button>
        </div>
      </header>

      {/* Notifications */}
      {errorMsg && (
        <StatusBanner tone="danger" title="Delivery Error" onDismiss={() => setErrorMsg(null)}>
          {errorMsg}
        </StatusBanner>
      )}
      {successMsg && (
        <StatusBanner tone="success" title="Success" onDismiss={() => setSuccessMsg(null)}>
          {successMsg}
        </StatusBanner>
      )}

      {loading ? (
        <div className="space-y-4">
          <SurfaceCard className="h-32 animate-pulse bg-canvas" />
          <SurfaceCard className="h-48 animate-pulse bg-canvas" />
        </div>
      ) : !session ? (
        <SurfaceCard className="p-8 text-center">
          <Package className="mx-auto h-12 w-12 text-muted" />
          <h2 className="mt-3 text-lg font-bold text-primary">No active delivery</h2>
          <p className="mt-1 text-sm text-secondary">
            {orderIdParam
              ? `Nothing found for order ${orderIdParam}.`
              : 'New jobs appear on your shift.'}
          </p>
          <div className="mt-5">
            <Button variant="primary" onClick={() => navigate('/courier')}>
              Back to my shift
            </Button>
          </div>
        </SurfaceCard>
      ) : (
        <div className="space-y-5">
          {/* Active Job Switcher Bar */}
          {allDeliveries.length > 1 && (
            <SurfaceCard className="p-3.5" bodyClassName="space-y-2.5">
              <div className="flex items-center justify-between text-xs">
                <span className="font-semibold text-primary">
                  Today's Jobs ({allDeliveries.length})
                </span>
              </div>
              <div className="flex items-center gap-2 overflow-x-auto pb-1">
                {allDeliveries.map((job) => {
                  const isSelected = job.deliveryId === session.deliveryId;
                  return (
                    <button
                      key={job.deliveryId}
                      type="button"
                      onClick={() => navigate(`/courier/delivery/${job.deliveryId}`)}
                      className={cn(
                        'flex items-center gap-2 shrink-0 rounded-lg border px-3 py-1.5 text-xs font-semibold transition-all touch-manipulation cursor-pointer',
                        isSelected
                          ? 'border-brand-primary bg-brand-subtle text-brand-primary shadow-sm'
                          : 'border-border-subtle bg-card text-secondary hover:border-brand-primary hover:text-primary'
                      )}
                    >
                      <span className="font-mono">{job.trackingNumber}</span>
                      <FsmStatusBadge state={job.currentState || 'ASSIGNED'} size="sm" />
                    </button>
                  );
                })}
              </div>
            </SurfaceCard>
          )}

          {/* Visual FSM Stepper Card */}
          <SurfaceCard className="p-5" bodyClassName="space-y-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <span className="font-mono text-sm font-bold text-brand-primary">
                  {session.trackingNumber}
                </span>
              </div>
            </div>

            {/* Stepper with Touch Density */}
            <div className="py-2">
              <DeliveryProgressStepper
                current={(session.currentState || 'CREATED') as DeliveryState}
                viaHubs={viaHubs}
                density="touch"
              />
            </div>
          </SurfaceCard>

          {session.deliveryId &&
            (session.currentState === 'DELIVERED' || session.currentState === 'RETURNED') && (
              <ProofOfDeliveryPanel
                deliveryId={session.deliveryId}
                returned={session.currentState === 'RETURNED'}
              />
            )}

          {orderCancelled && session.currentState !== 'CANCELLED' && (
            <StatusBanner tone="danger" title="This order was cancelled">
              Do not pick it up or collect any cash. Ask your dispatcher what to do with it.
            </StatusBanner>
          )}

          {atPickup && session.merchantId && !orderCancelled && (
            <StatusBanner tone="info" title={session.merchantName ?? 'Shop pickup'}>
              <span className="block">Collect all this shop's parcels with one payment.</span>
              <Button
                variant="outline"
                className="mt-2 min-h-target"
                onClick={() => navigate(`/courier/shops/${session.merchantId}`)}
              >
                Open the shop
              </Button>
            </StatusBanner>
          )}

          {jobError && (
            <StatusBanner tone="danger" title="Addresses not loaded">
              <span className="block">{jobError}</span>
              <Button
                variant="outline"
                className="mt-2 min-h-target"
                onClick={() => void loadJob()}
              >
                Try again
              </Button>
            </StatusBanner>
          )}

          {shownJob && !shownJob.cancelled && mine && (
            <JobDetailsCard
              job={shownJob}
              viaHubs={viaHubs}
              state={session.currentState}
              pickupDistrict={session.pickupDistrict}
              deliveryDistrict={session.deliveryDistrict}
              cashConfirmed={cashConfirmed}
              onCashConfirmedChange={(checked) => setConfirmedCash(checked ? cashKey : null)}
            />
          )}

          {!orderCancelled && (
            <OneTapStateTransitionCard
              session={session}
              onTransition={handleTransition}
              handedIn={!mine}
              isPoDVerified={isPoDVerified}
              pendingState={pendingState}
            />
          )}

          {/* The one control for the next step, in the thumb zone. */}
          {!orderCancelled && mine && step && (
            <div className="sticky bottom-[76px] z-20 rounded-2xl border border-border-subtle bg-card p-3 shadow-ambient md:bottom-4">
              <SlideToTransitionBar
                key={`${session.deliveryId}:${session.currentState}`}
                label={step.label}
                confirmLabel={step.confirm}
                density="touch"
                disabled={pendingState !== null || (step.target === 'PICKED_UP' && cashBlocked)}
                icon={(() => {
                  const Icon = STEP_ICON[step.icon];
                  return <Icon className="h-5 w-5" />;
                })()}
                onConfirm={() => {
                  if (step.photo && !isPoDVerified) {
                    setIsPoDModalOpen(true);
                    return;
                  }
                  void handleTransition(step.target, undefined, step.note);
                }}
              />
              {step.target === 'PICKED_UP' && cashBlocked && shownJob ? (
                <p className="mt-2 text-center text-caption text-secondary">{CASH_FIRST}</p>
              ) : null}
            </div>
          )}

          {/* Proof of Delivery Capture Modal */}
          {session.deliveryId && (
            <ProofOfDeliveryCaptureModal
              open={isPoDModalOpen}
              onClose={() => setIsPoDModalOpen(false)}
              deliveryId={session.deliveryId}
              onVerified={() => {
                setProofFor(proofKey);
                setSuccessMsg('Photo saved.');
              }}
              returning={state === 'OUT_FOR_RETURN'}
              onComplete={() =>
                state === 'OUT_FOR_RETURN'
                  ? handleTransition('RETURNED', undefined, 'Returned to the sender with a photo')
                  : handleTransition('DELIVERED', undefined, 'Delivered with a photo')
              }
            />
          )}

          {/* Report Delivery Failure Modal */}
          {session.deliveryId && (
            <DeliveryFailureReportModal
              open={isFailureModalOpen}
              onClose={() => setIsFailureModalOpen(false)}
              deliveryId={session.deliveryId}
              trackingNumber={session.trackingNumber}
              title={failureTitle(state, viaHubs)}
              reasons={reasons}
              consequence={(reason) =>
                failureTarget(state, reason) === 'ATTEMPT_FAILED'
                  ? 'Bring the parcel to your hub afterwards.'
                  : 'This ends the job. Tell your dispatcher.'
              }
              onSubmitFailure={(reason, notes) =>
                handleTransition(failureTarget(state, reason), reason, notes)
              }
              loading={pendingState === 'FAILED' || pendingState === 'ATTEMPT_FAILED'}
            />
          )}
        </div>
      )}
    </main>
  );
}
