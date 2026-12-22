-- 10,000 public, non-expiring links for the redirect load test.
-- Keys are 'lt' + the number zero-padded to 5 digits (lt00001 .. lt10000), so redirect.js
-- can regenerate them. Safe to re-run: existing keys are left alone.
INSERT INTO short_urls (short_key, original_url, is_private, expires_at, created_by)
SELECT 'lt' || lpad(n::text, 5, '0'),
       'https://example.com/lt/' || n,
       FALSE,
       NULL,
       NULL
FROM generate_series(1, 10000) AS n
ON CONFLICT (short_key) DO NOTHING;

SELECT count(*) AS loadtest_links FROM short_urls WHERE short_key LIKE 'lt_____' AND original_url LIKE 'https://example.com/lt/%';
