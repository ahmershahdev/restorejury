package dev.ahmershah.restorejury.api.evidence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import dev.ahmershah.restorejury.core.RunEvidence;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class EvidenceRepository {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	public EvidenceRepository(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public boolean save(RunEvidence evidence) {
		String payload = this.json.writeValueAsString(evidence);
		int inserted = this.jdbc.sql("""
				INSERT INTO run_evidence (run_id, trial_uid, namespace, trial_name, verdict, finished_at, payload)
				VALUES (:id, :trial, :namespace, :name, :verdict, :finished, CAST(:payload AS jsonb))
				ON CONFLICT (run_id) DO NOTHING
				""")
			.param("id", evidence.id())
			.param("trial", evidence.trial().uid())
			.param("namespace", evidence.trial().namespace())
			.param("name", evidence.trial().name())
			.param("verdict", evidence.verdict().name())
			.param("finished", OffsetDateTime.ofInstant(Instant.parse(evidence.finishedAt()), ZoneOffset.UTC))
			.param("payload", payload)
			.update();
		if (inserted == 1) {
			return true;
		}
		boolean identical = this.jdbc
			.sql("SELECT payload = CAST(:payload AS jsonb) FROM run_evidence WHERE run_id = :id")
			.param("id", evidence.id())
			.param("payload", payload)
			.query(Boolean.class)
			.single();
		if (!identical) {
			throw new EvidenceConflictException();
		}
		return false;
	}

	public Optional<RunEvidence> find(UUID id) {
		return this.jdbc.sql("SELECT CAST(payload AS text) FROM run_evidence WHERE run_id = :id")
			.param("id", id)
			.query(String.class)
			.optional()
			.map(payload -> this.json.readValue(payload, RunEvidence.class));
	}

	public static class EvidenceConflictException extends RuntimeException {

		public EvidenceConflictException() {
			super("Existing run evidence differs from the submitted verdict");
		}

	}

}
