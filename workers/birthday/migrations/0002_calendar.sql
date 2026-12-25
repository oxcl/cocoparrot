-- Shamsi (Jalali) calendar support (docs/SHARED.md §7).
-- Each event is anchored in one calendar: a Jalali birthday comes round on the same Jalali month and day every year, so
-- its month/day/year are Jalali numbers. NULL-free, existing rows are Gregorian.
ALTER TABLE events ADD COLUMN calendar TEXT NOT NULL DEFAULT 'gregorian' CHECK (calendar IN ('gregorian', 'jalali'));

-- The calendar the user reads dates in (lists, notifications) and the default of the date forms.
ALTER TABLE settings ADD COLUMN calendar TEXT NOT NULL DEFAULT 'gregorian' CHECK (calendar IN ('gregorian', 'jalali'));
