-- Photos are now looked for along the whole trail, not only at its start: check the trails again.
UPDATE nature_photos SET checked_at = TIMESTAMPTZ '1970-01-01 00:00:00+00' WHERE site_id LIKE 'trail-%';
