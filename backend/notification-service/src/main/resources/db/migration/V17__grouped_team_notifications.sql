-- V17__grouped_team_notifications.sql
-- One team inbox entry per courier visit: when a dispatcher sends one courier for several of a shop's parcels,
-- the merchant sees "will collect 8 of your parcels" once instead of eight "courier assigned" rows.
-- Rows with the same audience and group key are that one entry; group_count says how many events it covers.

ALTER TABLE in_app_notifications ADD COLUMN IF NOT EXISTS group_key VARCHAR(100);
ALTER TABLE in_app_notifications ADD COLUMN IF NOT EXISTS group_count INTEGER NOT NULL DEFAULT 1;

CREATE UNIQUE INDEX IF NOT EXISTS uq_in_app_audience_group ON in_app_notifications (audience, group_key)
    WHERE group_key IS NOT NULL;

COMMENT ON COLUMN in_app_notifications.group_key IS 'Team rows with the same audience and key are one entry (e.g. courier:<id>:<correlationId>); NULL for a row of its own';
COMMENT ON COLUMN in_app_notifications.group_count IS 'How many events a grouped entry covers; 1 otherwise';
