-- Budgets are per feature ("translate", "search"): each has its own daily limit.
CREATE TABLE usage_by_feature (
  user_id INTEGER NOT NULL,
  day TEXT NOT NULL,
  feature TEXT NOT NULL,
  chars INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id, day, feature)
);
INSERT INTO usage_by_feature (user_id, day, feature, chars) SELECT user_id, day, 'translate', chars FROM usage;
DROP TABLE usage;
ALTER TABLE usage_by_feature RENAME TO usage;
