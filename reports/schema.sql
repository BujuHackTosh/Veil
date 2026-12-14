-- Veil install reports (Cloudflare D1). Apply with:
--   npx wrangler d1 execute veil-reports --remote --file schema.sql

-- One row per TV, per day, per outcome. "tv" is a random number the installer made up for this TV
-- (not derived from anything on the TV), so a reinstall on the same day isn't counted twice.
CREATE TABLE IF NOT EXISTS reports (
  rid          INTEGER PRIMARY KEY,
  ts           INTEGER NOT NULL,          -- unix seconds
  day          TEXT    NOT NULL,          -- YYYY-MM-DD (UTC)
  tv           TEXT    NOT NULL,
  model_key    TEXT    NOT NULL,          -- lower-case "brand|model|device"
  brand        TEXT    NOT NULL,
  manufacturer TEXT    NOT NULL,
  model        TEXT    NOT NULL,
  device       TEXT    NOT NULL,
  android      TEXT    NOT NULL,
  sdk          INTEGER NOT NULL,
  veil         TEXT    NOT NULL,
  os           TEXT    NOT NULL,          -- windows | macos | linux | android (the phone app)
  kind         TEXT    NOT NULL,          -- install | update
  result       TEXT    NOT NULL,          -- ok | failed | stopped
  stage        TEXT    NOT NULL,          -- where it ended: download | backup | install | setup | done
  error        TEXT    NOT NULL,          -- short code, "" when it worked
  started      INTEGER NOT NULL,          -- Veil answered on the TV after installing
  home_direct  INTEGER NOT NULL,          -- the Home button opens Veil without Google's launcher first
  UNIQUE (tv, day, kind, result, stage)
);
CREATE INDEX IF NOT EXISTS reports_model ON reports (model_key);
CREATE INDEX IF NOT EXISTS reports_ts ON reports (ts);

-- Models hidden from the public list (from the dashboard), for example when reports look fake.
CREATE TABLE IF NOT EXISTS hidden (model_key TEXT PRIMARY KEY);

-- Reports accepted per day, for the daily ceiling.
CREATE TABLE IF NOT EXISTS daily (day TEXT PRIMARY KEY, n INTEGER NOT NULL);
