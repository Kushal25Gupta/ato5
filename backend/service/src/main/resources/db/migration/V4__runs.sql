CREATE TABLE batch_run (
  id uuid PRIMARY KEY,
  owner_id text NOT NULL,
  request_key text NOT NULL,
  digest text NOT NULL,
  expected integer NOT NULL CHECK (expected BETWEEN 1 AND 100),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  UNIQUE(owner_id,request_key)
);
CREATE TABLE batch_chunk (
  run_id uuid NOT NULL REFERENCES batch_run,
  part text NOT NULL,
  generation integer NOT NULL DEFAULT 0 CHECK(generation BETWEEN 0 AND 3),
  lease_until timestamptz,
  failed boolean NOT NULL DEFAULT false,
  finished_at timestamptz,
  result_hash text,
  solved integer, unresolved integer, free integer, comparable integer,
  peak_mib integer NOT NULL DEFAULT 0,
  PRIMARY KEY(run_id,part),
  CHECK (NOT failed OR result_hash IS NULL),
  CHECK ((result_hash IS NOT NULL OR failed) = (finished_at IS NOT NULL)),
  CHECK (result_hash IS NULL OR (solved >= 0 AND unresolved >= 0 AND free BETWEEN 0 AND comparable))
);
CREATE TABLE batch_outbox (
  run_id uuid NOT NULL,
  part text NOT NULL,
  published_at timestamptz,
  PRIMARY KEY(run_id,part),
  FOREIGN KEY (run_id,part) REFERENCES batch_chunk
);
CREATE INDEX batch_unsent ON batch_outbox (run_id,part) WHERE published_at IS NULL;
