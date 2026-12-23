-- Several photos per site, shown in order of position (0 first). Photos already stored are kept, and their sites
-- are marked unchecked so that the next runs look for more.
ALTER TABLE nature_photos ADD COLUMN position INTEGER NOT NULL DEFAULT 0;
ALTER TABLE nature_photos DROP CONSTRAINT nature_photos_pkey;
ALTER TABLE nature_photos ADD PRIMARY KEY (site_id, position);
UPDATE nature_photos SET checked_at = TIMESTAMPTZ '1970-01-01 00:00:00+00';
