-- Signing in to the MCP server (src/oauth.ts): a code is swapped once for the key of the agent it stands for. The key
-- lies here encrypted with the code itself, of which only the hash is kept, and for two minutes.
CREATE TABLE oauth_codes (
	hash TEXT PRIMARY KEY,
	client_id TEXT NOT NULL,
	redirect_uri TEXT NOT NULL,
	challenge TEXT NOT NULL,                -- PKCE, S256
	key TEXT NOT NULL,
	expires_at INTEGER NOT NULL
);

-- The owner's website, told about the public part of the profile (src/website.ts). No row: there is none.
CREATE TABLE website_hook (
	id INTEGER PRIMARY KEY CHECK (id = 1),
	url TEXT NOT NULL,
	secret TEXT NOT NULL,                   -- signs what is sent, so it is needed as it is
	sent_hash TEXT,                         -- of the profile the website has
	sent_at INTEGER,
	problem TEXT                            -- why the last try failed
);
