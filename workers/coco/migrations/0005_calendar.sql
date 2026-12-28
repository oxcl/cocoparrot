CREATE TABLE calendar_settings (
	user_id INTEGER PRIMARY KEY,
	-- IANA zone the web app and the API's date ranges work in; a phone sends its own when it registers.
	time_zone TEXT NOT NULL DEFAULT 'UTC',
	week_start TEXT NOT NULL DEFAULT 'monday' CHECK (week_start IN ('monday', 'saturday', 'sunday')),
	-- Revision counter: whatever changes something takes the next number and stamps the rows it wrote.
	rev INTEGER NOT NULL DEFAULT 1,
	-- When the list of accounts in Coco Mail is due to be read again, and until when a run is doing it (epoch ms).
	accounts_due INTEGER NOT NULL DEFAULT 0,
	accounts_lease INTEGER NOT NULL DEFAULT 0,
	-- When a sync last started a refresh of the external calendars, and when the birthdays were last read.
	birthdays_at INTEGER NOT NULL DEFAULT 0
, pills_at INTEGER NOT NULL DEFAULT 0);

CREATE INDEX calendar_settings_due ON calendar_settings (accounts_due);

CREATE TABLE calendar_events (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	calendar_id TEXT NOT NULL,
	uid TEXT NOT NULL,
	title TEXT NOT NULL,
	location TEXT NOT NULL,
	notes TEXT NOT NULL,
	url TEXT NOT NULL,
	all_day INTEGER NOT NULL,
	-- The event's `start` and `end`: a date, or wall-clock time in time_zone.
	starts TEXT NOT NULL,
	ends TEXT NOT NULL,
	time_zone TEXT NOT NULL,
	color TEXT,
	rrule TEXT,
	exdates TEXT NOT NULL,
	series_id TEXT,
	original_start TEXT,
	alerts TEXT,
	status TEXT NOT NULL,
	busy INTEGER NOT NULL,
	-- JSON.
	organizer TEXT,
	attendees TEXT NOT NULL,
	response TEXT,
	sequence INTEGER NOT NULL,
	link TEXT,
	person TEXT,
	-- When its first time is (epoch ms, all-day events by the UTC day), to find what lies in a range.
	start_at INTEGER NOT NULL,
	end_at INTEGER NOT NULL,
	-- External events only: the provider's ids, the full read that last saw the row, and what comes from its series
	-- (Microsoft gives occurrences as bare times): 1 the UID, 2 everything but the times.
	remote_id TEXT,
	remote_series_id TEXT,
	run INTEGER NOT NULL DEFAULT 0,
	inherits INTEGER NOT NULL DEFAULT 0,
	created_at INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	deleted INTEGER NOT NULL,
	rev INTEGER NOT NULL, kind TEXT NOT NULL DEFAULT 'event', done_at INTEGER,
	PRIMARY KEY (user_id, id)
);

CREATE INDEX calendar_events_rev ON calendar_events (user_id, rev);

CREATE INDEX calendar_events_calendar ON calendar_events (user_id, calendar_id, deleted);

CREATE INDEX calendar_events_uid ON calendar_events (user_id, uid);

CREATE INDEX calendar_events_time ON calendar_events (user_id, start_at) WHERE deleted = 0;

CREATE INDEX calendar_events_repeating ON calendar_events (user_id) WHERE deleted = 0 AND rrule IS NOT NULL;

CREATE INDEX calendar_events_replacing ON calendar_events (user_id, series_id, original_start) WHERE deleted = 0 AND original_start IS NOT NULL;

CREATE TABLE calendar_event_alerts (
	user_id INTEGER NOT NULL,
	key TEXT NOT NULL,
	alerts TEXT,
	updated_at INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, key)
);

CREATE INDEX calendar_event_alerts_rev ON calendar_event_alerts (user_id, rev);

CREATE TABLE calendar_accounts (
	user_id INTEGER NOT NULL,
	account_id INTEGER NOT NULL,
	email TEXT NOT NULL,
	provider TEXT NOT NULL,
	-- 0: it has to be connected again in Coco Mail.
	ok INTEGER NOT NULL,
	-- When it was last begun and when it is due again; until `lease` a run is busy with it (all epoch ms).
	read_at INTEGER NOT NULL DEFAULT 0,
	due INTEGER NOT NULL DEFAULT 0,
	lease INTEGER NOT NULL DEFAULT 0,
	failures INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (user_id, account_id)
);

CREATE INDEX calendar_accounts_due ON calendar_accounts (due);

CREATE TABLE calendar_sources (
	user_id INTEGER NOT NULL,
	calendar_id TEXT NOT NULL,
	account_id INTEGER NOT NULL,
	provider TEXT NOT NULL,
	remote_id TEXT NOT NULL,
	-- As the provider last gave them: ours change only when these do, so a new name or colour chosen here stays.
	remote_name TEXT NOT NULL,
	remote_color TEXT NOT NULL,
	time_zone TEXT NOT NULL,
	-- The account's own calendar, so "me" among an event's attendees is the user.
	mine INTEGER NOT NULL,
	-- Google's syncToken or Microsoft's deltaLink of the last complete read, and the next page of the one under way.
	cursor TEXT,
	page TEXT,
	-- Full reads are numbered: a row the last one didn't see is gone.
	run INTEGER NOT NULL DEFAULT 0,
	reading_full INTEGER NOT NULL DEFAULT 0,
	window_from INTEGER NOT NULL DEFAULT 0,
	window_to INTEGER NOT NULL DEFAULT 0,
	full_at INTEGER NOT NULL DEFAULT 0,
	-- Some occurrences came without their series: it has to be asked for.
	missing_series INTEGER NOT NULL DEFAULT 0,
	-- As in accounts.
	read_at INTEGER NOT NULL DEFAULT 0,
	due INTEGER NOT NULL DEFAULT 0,
	lease INTEGER NOT NULL DEFAULT 0,
	failures INTEGER NOT NULL DEFAULT 0,
	PRIMARY KEY (user_id, calendar_id)
);

CREATE INDEX calendar_sources_due ON calendar_sources (due);

CREATE TABLE calendar_remote_series (
	user_id INTEGER NOT NULL,
	calendar_id TEXT NOT NULL,
	remote_id TEXT NOT NULL,
	-- JSON.
	fields TEXT NOT NULL,
	run INTEGER NOT NULL,
	PRIMARY KEY (user_id, calendar_id, remote_id)
);

CREATE TABLE calendar_devices (
	id TEXT PRIMARY KEY,
	user_id INTEGER NOT NULL,
	name TEXT NOT NULL,
	installation_id TEXT NOT NULL,
	session_id TEXT,
	push_token TEXT,
	created_at INTEGER NOT NULL,
	last_seen_at INTEGER NOT NULL
, push_transport TEXT NOT NULL DEFAULT 'none');

CREATE UNIQUE INDEX calendar_devices_installation ON calendar_devices (user_id, installation_id);

CREATE INDEX calendar_devices_session ON calendar_devices (session_id);

CREATE TABLE calendar_calendars (
	user_id INTEGER NOT NULL,
	id TEXT NOT NULL,
	name TEXT NOT NULL,
	color TEXT NOT NULL,
	kind TEXT NOT NULL CHECK (kind IN ('own', 'external', 'birthdays', 'pills')),
	visible INTEGER NOT NULL,
	-- External calendars only.
	account_id INTEGER,
	account_email TEXT,
	provider TEXT,
	error TEXT,
	is_default INTEGER NOT NULL,
	-- JSON lists of alerts.
	alerts TEXT NOT NULL,
	all_day_alerts TEXT NOT NULL,
	position INTEGER NOT NULL,
	updated_at INTEGER NOT NULL,
	-- A deleted calendar stays as a tombstone so other devices learn of it.
	deleted INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, id)
);

CREATE INDEX calendar_calendars_rev ON calendar_calendars (user_id, rev);

CREATE TABLE calendar_event_marks (
	user_id INTEGER NOT NULL,
	-- The series' id, else the event's.
	key TEXT NOT NULL,
	-- NULL: whatever fits the event by itself; 'none': not in the month.
	icon TEXT,
	label TEXT NOT NULL,
	updated_at INTEGER NOT NULL,
	rev INTEGER NOT NULL,
	PRIMARY KEY (user_id, key)
);

CREATE INDEX calendar_event_marks_rev ON calendar_event_marks (user_id, rev);
