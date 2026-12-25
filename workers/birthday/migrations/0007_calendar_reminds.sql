-- Coco Calendar reminds: nothing is sent from here any more, so what was sent and to which phones goes.
DROP TABLE sent;
DROP TABLE devices;
ALTER TABLE settings DROP COLUMN last_run_slot;
-- As far ahead as an alert of Coco Calendar can be.
UPDATE settings SET days_before = 28 WHERE days_before > 28;
