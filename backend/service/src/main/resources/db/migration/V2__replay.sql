CREATE TABLE replay_evidence (
  revision text PRIMARY KEY CHECK (revision ~ '^[a-f0-9]{64}$'),
  payload bytea NOT NULL,
  received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  reported_at timestamptz,
  service_day date NOT NULL,
  schedule_hash text NOT NULL,
  evidence_hash text NOT NULL
);
CREATE TRIGGER immutable_replay BEFORE UPDATE OR DELETE ON replay_evidence
  FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TABLE replay_outbox (
  revision text PRIMARY KEY REFERENCES replay_evidence(revision),
  published_at timestamptz
);
CREATE TABLE replay_selection (
  singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
  revision text NOT NULL REFERENCES replay_evidence(revision)
);
