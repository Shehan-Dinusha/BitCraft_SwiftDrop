-- Why a parcel was not delivered: the reason of its latest failing step (DeliveryFailureReason), on failed
-- outcomes only.
ALTER TABLE analytics_order_projection ADD COLUMN outcome_reason VARCHAR(32);

CREATE INDEX idx_projection_failed ON analytics_order_projection (outcome_at) WHERE outcome = 'FAILED';

-- Rebuild every order from its stored events when the service starts, so orders that failed before this
-- release get their reason too. Only derived rows change.
UPDATE processed_telemetry_events SET projection_applied = FALSE;
