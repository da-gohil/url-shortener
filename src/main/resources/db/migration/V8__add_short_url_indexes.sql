-- My URLs lists one owner's links newest first; without this every listing scans the
-- whole table. It also covers the foreign key, so deleting a user doesn't scan either.
CREATE INDEX idx_short_urls_created_by_created_at ON short_urls (created_by, created_at DESC);

-- Most links never expire, so only index the ones that do (expiry sort and cleanup).
CREATE INDEX idx_short_urls_expires_at ON short_urls (expires_at) WHERE expires_at IS NOT NULL;
