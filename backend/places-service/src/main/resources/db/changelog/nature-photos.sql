-- One downloaded Wikimedia Commons photo per nature site; image is null when none was found near it.
CREATE TABLE nature_photos (
  site_id TEXT PRIMARY KEY,
  image BYTEA,
  author TEXT,
  license TEXT,
  license_url TEXT,
  page_url TEXT,
  checked_at TIMESTAMPTZ NOT NULL
);
