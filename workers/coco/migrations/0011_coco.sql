-- The apps that are turned on (workers/coco/src/apps.ts).
CREATE TABLE coco_apps (
	app TEXT PRIMARY KEY,
	on_since INTEGER NOT NULL
);

-- What the owner set for the whole server in Coco Cloud, encrypted with SETTINGS_KEY. `ai`: the settings of workers/ai, as JSON.
CREATE TABLE coco_settings (
	name TEXT PRIMARY KEY,
	value TEXT NOT NULL
);
