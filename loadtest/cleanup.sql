-- Removes the links seed.sql inserted (matched on both key pattern and URL, so real links are safe).
DELETE FROM short_urls
WHERE short_key ~ '^lt[0-9]{5}$'
  AND original_url LIKE 'https://example.com/lt/%';
