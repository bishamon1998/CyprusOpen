-- The first search along the routes dropped some photos stored before. Check the trails with room for more again;
-- stored photos are now kept.
UPDATE nature_photos SET checked_at = TIMESTAMPTZ '1970-01-01 00:00:00+00'
WHERE site_id LIKE 'trail-%'
  AND site_id IN (SELECT site_id FROM nature_photos GROUP BY site_id HAVING count(image) < 5);
