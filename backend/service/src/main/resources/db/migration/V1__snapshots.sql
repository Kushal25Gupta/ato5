CREATE TABLE snapshot (
  city text NOT NULL,
  revision text NOT NULL CHECK (revision ~ '^[a-f0-9]{64}$'),
  manifest jsonb NOT NULL,
  payload bytea NOT NULL,
  subway bytea NOT NULL,
  staged_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (city, revision)
);
CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Snapshots are append-only'; END $$;
CREATE TRIGGER preserve_snapshot BEFORE UPDATE OR DELETE ON snapshot
  FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TABLE active_snapshot (
  city text PRIMARY KEY,
  revision text NOT NULL,
  FOREIGN KEY (city, revision) REFERENCES snapshot(city, revision)
);
