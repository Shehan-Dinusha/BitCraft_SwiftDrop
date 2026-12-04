-- Step 18: the merchant's own order reference, so webhooks can carry it as merchantOrderReference.
--
-- order.created carries it as externalRef since common-contracts PR #238: exactly what the merchant sent to the
-- order service, at most 128 characters. It is stored with the order's ownership row, written once by the same
-- insert-if-absent as the owner and tracking number, and never updated afterwards.
--
-- Nullable with no default: customer orders have no reference, and neither do orders created before the field
-- existed. Existing rows keep NULL; nothing is backfilled and orderId is never a substitute.
--
-- No unique constraint and no index. Uniqueness per merchant is the order service's rule (its own unique index on
-- (merchant_id, external_ref)). Here it could reject a legitimate order.created: the order service publishes before
-- its commit, so a request that loses its idempotency race can still emit an event for a rolled-back order with the
-- same reference. Nothing in this service looks orders up by reference.
--
-- Additive and forward-only: a catalog-only change, no row is rewritten.

ALTER TABLE order_merchant_map
    ADD COLUMN merchant_order_ref VARCHAR(128);

COMMENT ON COLUMN order_merchant_map.merchant_order_ref IS
    'The merchant''s own order reference (order.created externalRef), exactly as sent. NULL for customer orders '
    'and orders created before order.created carried it.';
