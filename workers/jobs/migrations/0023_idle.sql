-- The newest row of `activity` when there was last nothing for Coco to do. Until there is a newer one it needn't look again.
ALTER TABLE settings ADD COLUMN idle_as_of INTEGER;
