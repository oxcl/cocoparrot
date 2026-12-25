ALTER TABLE accounts ADD COLUMN at_enc TEXT;     -- cached access token (AES-GCM), shared by all isolates so opening mail skips the token round-trip
ALTER TABLE accounts ADD COLUMN at_exp INTEGER;  -- ms epoch
