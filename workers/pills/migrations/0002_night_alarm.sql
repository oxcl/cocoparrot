-- A nag or single reminder rings as a loud alarm at night (22:00-07:00 on the phone).
ALTER TABLE pills ADD COLUMN night_alarm INTEGER NOT NULL DEFAULT 0;
