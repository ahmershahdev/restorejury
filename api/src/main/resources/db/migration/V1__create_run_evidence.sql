CREATE TABLE run_evidence (
    run_id uuid PRIMARY KEY,
    trial_uid varchar(128) NOT NULL,
    namespace varchar(253) NOT NULL,
    trial_name varchar(253) NOT NULL,
    verdict varchar(6) NOT NULL CHECK (verdict IN ('Passed', 'Failed', 'Error')),
    finished_at timestamptz NOT NULL,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    recorded_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX run_evidence_trial_history ON run_evidence (trial_uid, finished_at DESC, run_id DESC);
CREATE INDEX run_evidence_recent ON run_evidence (finished_at DESC, run_id DESC);
