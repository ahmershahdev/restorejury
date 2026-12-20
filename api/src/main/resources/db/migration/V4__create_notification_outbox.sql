CREATE TABLE notification_outbox (
    run_id uuid NOT NULL REFERENCES run_evidence(run_id),
    channel varchar(8) NOT NULL CHECK (channel IN ('webhook', 'email')),
    trial_uid varchar(128) NOT NULL,
    chain_index bigint NOT NULL,
    previous_verdict varchar(6) NOT NULL CHECK (previous_verdict IN ('Passed', 'Failed', 'Error')),
    available_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    lease_token uuid,
    lease_until timestamptz,
    delivered_at timestamptz,
    last_error varchar(100),
    PRIMARY KEY (run_id, channel),
    CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);

CREATE INDEX notification_ready ON notification_outbox (channel, available_at)
    WHERE delivered_at IS NULL;
CREATE INDEX notification_order ON notification_outbox (channel, trial_uid, chain_index)
    WHERE delivered_at IS NULL;
