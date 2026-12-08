-- short_urls kept its times without a time zone, unlike users and audit_events. The app
-- writes them as UTC, so existing values are read as UTC; from here on PostgreSQL stores
-- an absolute instant and column defaults no longer depend on the session's time zone.
ALTER TABLE short_urls
    ALTER COLUMN expires_at TYPE TIMESTAMP WITH TIME ZONE USING expires_at AT TIME ZONE 'UTC',
    ALTER COLUMN created_at TYPE TIMESTAMP WITH TIME ZONE USING created_at AT TIME ZONE 'UTC';
