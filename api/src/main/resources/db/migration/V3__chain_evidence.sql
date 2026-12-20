CREATE FUNCTION restorejury_evidence_hash(prior_hash text, evidence jsonb)
RETURNS text
LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
SET search_path = pg_catalog
AS $$
    SELECT encode(sha256(decode(prior_hash, 'hex') || convert_to(evidence::text, 'UTF8')), 'hex')
$$;

ALTER TABLE run_evidence
    ADD COLUMN chain_index bigint,
    ADD COLUMN previous_hash text,
    ADD COLUMN evidence_hash text;

CREATE TABLE evidence_chain_head (
    singleton boolean PRIMARY KEY CHECK (singleton),
    last_index bigint NOT NULL CHECK (last_index >= 0),
    last_hash text NOT NULL CHECK (last_hash ~ '^[0-9a-f]{64}$')
);

DO $$
DECLARE
    item record;
    chain_position bigint := 0;
    prior_hash text := repeat('0', 64);
    current_hash text;
BEGIN
    FOR item IN SELECT run_id, payload FROM run_evidence ORDER BY recorded_at, run_id
    LOOP
        chain_position := chain_position + 1;
        current_hash := restorejury_evidence_hash(prior_hash, item.payload);
        UPDATE run_evidence SET chain_index = chain_position, previous_hash = prior_hash, evidence_hash = current_hash
            WHERE run_id = item.run_id;
        prior_hash := current_hash;
    END LOOP;
    INSERT INTO evidence_chain_head (singleton, last_index, last_hash) VALUES (true, chain_position, prior_hash);
END $$;

ALTER TABLE run_evidence
    ALTER COLUMN chain_index SET NOT NULL,
    ALTER COLUMN previous_hash SET NOT NULL,
    ALTER COLUMN evidence_hash SET NOT NULL,
    ADD CONSTRAINT run_evidence_chain_index_unique UNIQUE (chain_index),
    ADD CHECK (chain_index > 0),
    ADD CHECK (previous_hash ~ '^[0-9a-f]{64}$'),
    ADD CHECK (evidence_hash ~ '^[0-9a-f]{64}$');
