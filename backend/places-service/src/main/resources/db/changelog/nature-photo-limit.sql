-- Up to 20 photos per site instead of 5: check the sites that have photos again.
UPDATE nature_photos SET checked_at = TIMESTAMPTZ '1970-01-01 00:00:00+00'
WHERE site_id IN (SELECT site_id FROM nature_photos WHERE image IS NOT NULL);
-- Two trails named Aphrodite, in Akamas and at Cape Greco, were stored as one: import the trails again at start-up.
UPDATE nature_sites SET retrieved_at = TIMESTAMPTZ '1970-01-01 00:00:00+00';
-- Its photos are due an hour from now, in the next daily run, when the trails are already separate.
UPDATE nature_photos SET checked_at = now() - INTERVAL '30 days' + INTERVAL '1 hour' WHERE site_id = 'trail-58';
