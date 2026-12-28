-- The apps that are turned on (workers/coco/src/apps.ts).
CREATE TABLE coco_apps (
	app TEXT PRIMARY KEY,
	on_since INTEGER NOT NULL
);
