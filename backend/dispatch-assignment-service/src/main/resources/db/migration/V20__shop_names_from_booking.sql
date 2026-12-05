-- V20__shop_names_from_booking.sql
-- A shop's parcels used to get the shop's name only when the shop pressed Ready, so the dispatcher saw "Shop" for
-- parcels booked since. New parcels now take the name at booking; this names the existing ones from the shop's
-- newest named parcel. A shop with no named parcel at all is named by its next booking (or Ready).

UPDATE dispatch_assignments a
SET merchant_name = named.merchant_name
FROM (
    SELECT DISTINCT ON (merchant_id) merchant_id, merchant_name
    FROM dispatch_assignments
    WHERE merchant_name IS NOT NULL
    ORDER BY merchant_id, created_at DESC
) named
WHERE a.merchant_id = named.merchant_id
  AND a.customer_id = a.merchant_id
  AND a.merchant_name IS NULL;
