-- Each consumer's effect is also its durable deduplication key.
CREATE TABLE replay_projection (
  revision text PRIMARY KEY REFERENCES replay_evidence(revision),
  counts jsonb NOT NULL,
  samples jsonb NOT NULL,
  projected_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE replay_audit (
  revision text PRIMARY KEY REFERENCES replay_evidence(revision),
  computed_digest text NOT NULL,
  verified boolean GENERATED ALWAYS AS (revision = computed_digest) STORED,
  checked_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
