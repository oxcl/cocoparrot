-- A phone's sync no longer starts a refresh of the external calendars, so nothing asks when the last one was.
ALTER TABLE settings DROP COLUMN refreshed_at;
