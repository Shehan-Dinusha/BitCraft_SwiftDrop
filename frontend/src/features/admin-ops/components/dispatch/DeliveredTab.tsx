import { ArrowRight } from 'lucide-react';
import { Button } from '@/design-system';
import { ChoiceChip } from '@/design-system/components/ChoiceChip/ChoiceChip';
import type { DeliverySessionResponse } from '@/services/api/deliveryApi';
import { districtLabel } from '@/features/profile/profileFormat';
import { colomboIsoToday, recentDays } from '@/utils/recentDays';
import { Badge, CELL, DispatchTable, TabEmpty } from './DispatchTable';

/** Days offered as chips; any earlier day is picked with the date box. */
const CHIP_DAYS = 7;

const timeFormat = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' });
const finishedAt = (delivery: DeliverySessionResponse) =>
  delivery.currentState === 'RETURNED' ? delivery.returnedAt : delivery.deliveredAt;

/** Search over what the Delivered rows show. */
export const matchesFinished = (delivery: DeliverySessionResponse, query: string) => {
  const term = query.trim().toLowerCase();
  if (!term) return true;
  return [
    delivery.trackingNumber,
    delivery.courierName,
    delivery.merchantName,
    districtLabel(delivery.pickupDistrict),
    districtLabel(delivery.deliveryDistrict)
  ].some((value) => value?.toLowerCase().includes(term));
};

/** Parcels of the district delivered, or returned to the sender, on one day, with their proof. */
export function DeliveredTab({
  deliveries,
  district,
  day,
  onDayChange,
  searching,
  onOpen
}: {
  deliveries: DeliverySessionResponse[] | undefined;
  /** The dispatcher's district, to tell parcels sent out from ones received. */
  district?: string | null;
  /** yyyy-MM-dd */
  day: string;
  onDayChange: (day: string) => void;
  searching: boolean;
  onOpen: (delivery: DeliverySessionResponse) => void;
}) {
  const days = recentDays(CHIP_DAYS);
  const olderDay = !days.some((d) => d.iso === day);
  return (
    <div>
      <div className="flex flex-wrap items-center gap-2 px-3 pb-3">
        <div role="group" aria-label="Day" className="flex gap-1.5 overflow-x-auto">
          {days.map((d) => (
            <ChoiceChip
              key={d.iso}
              selected={d.iso === day}
              onClick={() => onDayChange(d.iso)}
              className="shrink-0 whitespace-nowrap"
            >
              {d.label}
            </ChoiceChip>
          ))}
        </div>
        <label className="flex items-center gap-2 text-caption font-medium text-secondary">
          Other day
          <input
            type="date"
            max={colomboIsoToday()}
            value={olderDay ? day : ''}
            onChange={(event) => event.target.value && onDayChange(event.target.value)}
            className="h-[34px] rounded-md border border-border-subtle bg-card px-2 text-sm text-primary focus-visible:outline-border-focus"
          />
        </label>
      </div>

      {deliveries === undefined ? null : deliveries.length === 0 ? (
        <TabEmpty searching={searching} title="Nothing delivered on this day" />
      ) : (
        <DispatchTable
          label="Delivered parcels"
          headers={['Order', 'Route', 'Courier', 'Outcome', 'Time', 'Action']}
        >
          {deliveries.map((delivery) => {
            const returned = delivery.currentState === 'RETURNED';
            const when = finishedAt(delivery);
            const crossDistrict =
              delivery.pickupDistrict && delivery.deliveryDistrict && delivery.pickupDistrict !== delivery.deliveryDistrict;
            const direction = !district || !crossDistrict
              ? null
              : delivery.pickupDistrict === district
                ? 'Sent out'
                : 'Received';
            return (
              <tr key={delivery.deliveryId} className="hover:bg-canvas">
                <td className={CELL}>
                  <div className="flex flex-col">
                    <span className="whitespace-nowrap font-mono font-semibold">{delivery.trackingNumber}</span>
                    {delivery.merchantName ? (
                      <span className="text-caption text-secondary">{delivery.merchantName}</span>
                    ) : null}
                  </div>
                </td>
                <td className={CELL}>
                  <div className="flex flex-col">
                    <span className="inline-flex items-center gap-1.5 whitespace-nowrap">
                      {districtLabel(delivery.pickupDistrict) || 'Unknown'}
                      <ArrowRight aria-label="to" className="size-3.5 text-muted" />
                      {districtLabel(delivery.deliveryDistrict) || 'Unknown'}
                    </span>
                    {direction ? <span className="text-caption text-secondary">{direction}</span> : null}
                  </div>
                </td>
                <td className={CELL}>{delivery.courierName ?? '—'}</td>
                <td className={CELL}>
                  <Badge tone={returned ? 'warning' : 'success'}>{returned ? 'Returned' : 'Delivered'}</Badge>
                </td>
                <td className={`${CELL} whitespace-nowrap text-secondary`}>
                  {when ? timeFormat.format(new Date(when)) : '—'}
                </td>
                <td className={`${CELL} text-right`}>
                  <Button
                    variant="outline"
                    density="compact"
                    aria-label={`View proof for ${delivery.trackingNumber}`}
                    onClick={() => onOpen(delivery)}
                  >
                    View proof
                  </Button>
                </td>
              </tr>
            );
          })}
        </DispatchTable>
      )}
    </div>
  );
}
