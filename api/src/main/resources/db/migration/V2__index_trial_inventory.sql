CREATE INDEX run_evidence_trial_inventory
    ON run_evidence (namespace, trial_name, trial_uid, finished_at DESC, run_id DESC);
