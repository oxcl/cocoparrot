-- Tiers renamed to a priority scale: urgent > important > normal > updates > noise > disposable
UPDATE accounts SET tier = CASE tier WHEN 'people' THEN 'important' WHEN 'paid' THEN 'normal' WHEN 'liked' THEN 'updates' WHEN 'meh' THEN 'noise' ELSE tier END;
UPDATE messages SET tier = CASE tier WHEN 'people' THEN 'important' WHEN 'paid' THEN 'normal' WHEN 'liked' THEN 'updates' WHEN 'meh' THEN 'noise' ELSE tier END WHERE tier IS NOT NULL;
-- the column default is still the old 'liked' (SQLite cannot change it): new accounts get 'updates'
CREATE TRIGGER accounts_default_tier AFTER INSERT ON accounts WHEN NEW.tier = 'liked' BEGIN UPDATE accounts SET tier = 'updates' WHERE id = NEW.id; END;
