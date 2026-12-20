package dev.ahmershah.restorejury.api.evidence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.ahmershah.restorejury.core.RunEvidence;
import dev.ahmershah.restorejury.core.Phase;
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

	public EvidencePage<RunEvidence> runs(int limit, String cursor, String trialUid, Phase verdict) {
		var after = EvidenceCursor.decode(this.json, cursor, EvidenceCursor.Run.class);
		List<RunRow> rows = this.jdbc.sql("""
				SELECT CAST(payload AS text) AS payload, finished_at FROM run_evidence
				WHERE (CAST(:trial AS varchar) IS NULL OR trial_uid = :trial)
				  AND (CAST(:verdict AS varchar) IS NULL OR verdict = :verdict)
				  AND (CAST(:finished AS timestamptz) IS NULL OR (finished_at, run_id) <
				       (CAST(:finished AS timestamptz), CAST(:id AS uuid)))
				ORDER BY finished_at DESC, run_id DESC LIMIT :limit
				""")
			.param("trial", trialUid)
			.param("verdict", verdict == null ? null : verdict.name())
			.param("finished",
					after == null ? null : OffsetDateTime.ofInstant(Instant.parse(after.finishedAt()), ZoneOffset.UTC))
			.param("id", after == null ? null : after.id())
			.param("limit", limit + 1)
			.query((result, row) -> new RunRow(this.json.readValue(result.getString("payload"), RunEvidence.class),
					result.getObject("finished_at", OffsetDateTime.class).toInstant().toString()))
			.list();
		var page = rows.subList(0, Math.min(limit, rows.size()));
		String next = null;
		if (rows.size() > limit) {
			RunRow last = page.getLast();
			next = EvidenceCursor.encode(this.json, new EvidenceCursor.Run(last.finishedAt(), last.evidence().id()));
		}
		return new EvidencePage<>(page.stream().map(RunRow::evidence).toList(), next);
	}

	public EvidencePage<RunEvidence> trials(int limit, String cursor) {
		var after = EvidenceCursor.decode(this.json, cursor, EvidenceCursor.Trial.class);
		List<RunEvidence> rows = this.jdbc.sql("""
				SELECT DISTINCT ON (namespace, trial_name, trial_uid) CAST(payload AS text) FROM run_evidence
				WHERE (namespace, trial_name, trial_uid) > (:namespace, :name, :uid)
				ORDER BY namespace, trial_name, trial_uid, finished_at DESC, run_id DESC LIMIT :limit
				""")
			.param("namespace", after == null ? "" : after.namespace())
			.param("name", after == null ? "" : after.name())
			.param("uid", after == null ? "" : after.uid())
			.param("limit", limit + 1)
			.query(String.class)
			.list()
			.stream()
			.map(payload -> this.json.readValue(payload, RunEvidence.class))
			.toList();
		var page = rows.subList(0, Math.min(limit, rows.size()));
		String next = null;
		if (rows.size() > limit) {
			var last = page.getLast().trial();
			next = EvidenceCursor.encode(this.json,
					new EvidenceCursor.Trial(last.namespace(), last.name(), last.uid()));
		}
		return new EvidencePage<>(page, next);
	}

	public Optional<RunEvidence> latestTrial(String uid) {
		return this.jdbc.sql("""
				SELECT CAST(payload AS text) FROM run_evidence WHERE trial_uid = :uid
				ORDER BY finished_at DESC, run_id DESC LIMIT 1
				""")
			.param("uid", uid)
			.query(String.class)
			.optional()
			.map(payload -> this.json.readValue(payload, RunEvidence.class));
	}

	private record RunRow(RunEvidence evidence, String finishedAt) {
	}

	public static class EvidenceConflictException extends RuntimeException {

		public EvidenceConflictException() {
			super("Existing run evidence differs from the submitted verdict");
		}

	}

}
