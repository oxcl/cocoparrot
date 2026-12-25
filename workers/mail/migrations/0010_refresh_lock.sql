ALTER TABLE accounts ADD COLUMN refresh_lock INTEGER;  -- proton: ms timestamp while some isolate is rotating the refresh token (single-flight across isolates)
