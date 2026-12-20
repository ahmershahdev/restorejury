package dev.ahmershah.restorejury.api.evidence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class EvidenceVerifier {

	private final JdbcClient jdbc;

	public EvidenceVerifier(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public Verification verify() {
		return this.jdbc.sql("""
				WITH ordered AS (
				    SELECT chain_index, previous_hash, evidence_hash,
				        row_number() OVER (ORDER BY chain_index) AS expected_index,
				        lag(evidence_hash, 1, repeat('0', 64)) OVER (ORDER BY chain_index) AS expected_previous,
				        restorejury_evidence_hash(previous_hash, payload) AS expected_hash,
				        (run_id::text = payload->>'id' AND trial_uid = payload->'trial'->>'uid'
				            AND namespace = payload->'trial'->>'namespace' AND trial_name = payload->'trial'->>'name'
				            AND verdict = payload->>'verdict' AND CASE
				                WHEN pg_input_is_valid(payload->>'finishedAt', 'timestamp with time zone')
				                THEN finished_at = CAST(payload->>'finishedAt' AS timestamptz)
				                ELSE false END) AS metadata_matches
				    FROM run_evidence
				), summary AS (
				    SELECT count(*) AS entries, COALESCE(bool_and(chain_index = expected_index
				        AND previous_hash = expected_previous AND evidence_hash = expected_hash
				        AND metadata_matches IS TRUE), true) AS valid
				    FROM ordered
				)
				SELECT entries, COALESCE(summary.valid AND head.last_index = entries
				    AND head.last_hash = COALESCE((SELECT evidence_hash FROM run_evidence
				        ORDER BY chain_index DESC LIMIT 1), repeat('0', 64)), false) AS valid,
				    head.last_hash
				FROM summary LEFT JOIN evidence_chain_head head ON head.singleton
				""")
			.query((row, number) -> new Verification(row.getLong("entries"), row.getBoolean("valid"),
					row.getString("last_hash")))
			.single();
	}

	public record Verification(long entries, boolean valid, String headHash) {
	}

}
