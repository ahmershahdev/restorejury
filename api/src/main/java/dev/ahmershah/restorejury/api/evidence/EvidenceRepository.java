package dev.ahmershah.restorejury.api.evidence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.ahmershah.restorejury.api.notification.NotificationOutbox;
import dev.ahmershah.restorejury.core.RunEvidence;
import dev.ahmershah.restorejury.core.Phase;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class EvidenceRepository {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	private final TransactionTemplate transactions;

	private final NotificationOutbox notifications;

	public EvidenceRepository(JdbcClient jdbc, JsonMapper json, PlatformTransactionManager transactionManager,
			NotificationOutbox notifications) {
		this.jdbc = jdbc;
		this.json = json;
		this.transactions = new TransactionTemplate(transactionManager);
		this.notifications = notifications;
	}

	public boolean save(RunEvidence evidence) {
		return Boolean.TRUE.equals(this.transactions.execute(status -> append(evidence)));
	}

	private boolean append(RunEvidence evidence) {
		String payload = this.json.writeValueAsString(evidence);
		ChainHead head = this.jdbc
			.sql("SELECT last_index, last_hash FROM evidence_chain_head WHERE singleton FOR UPDATE")
			.query((row, number) -> new ChainHead(row.getLong(1), row.getString(2)))
			.single();
		Optional<String> inserted = this.jdbc.sql("""
				INSERT INTO run_evidence (run_id, trial_uid, namespace, trial_name, verdict, finished_at, payload,
				    chain_index, previous_hash, evidence_hash)
				VALUES (:id, :trial, :namespace, :name, :verdict, :finished, CAST(:payload AS jsonb),
				    :position, :previous, restorejury_evidence_hash(:previous, CAST(:payload AS jsonb)))
				ON CONFLICT (run_id) DO NOTHING
				RETURNING evidence_hash
				""")
			.param("id", evidence.id())
			.param("trial", evidence.trial().uid())
			.param("namespace", evidence.trial().namespace())
			.param("name", evidence.trial().name())
			.param("verdict", evidence.verdict().name())
			.param("finished", OffsetDateTime.ofInstant(Instant.parse(evidence.finishedAt()), ZoneOffset.UTC))
			.param("payload", payload)
			.param("position", head.index() + 1)
			.param("previous", head.hash())
			.query(String.class)
			.optional();
		if (inserted.isPresent()) {
			this.jdbc.sql("UPDATE evidence_chain_head SET last_index = :index, last_hash = :hash WHERE singleton")
				.param("index", head.index() + 1)
				.param("hash", inserted.orElseThrow())
				.update();
			this.notifications.enqueueIfChanged(evidence.id());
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

	private record ChainHead(long index, String hash) {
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

	public List<RunEvidence> latestTrials() {
		return this.jdbc.sql("""
				SELECT DISTINCT ON (namespace, trial_name, trial_uid) CAST(payload AS text) FROM run_evidence
				ORDER BY namespace, trial_name, trial_uid, finished_at DESC, run_id DESC
				""")
			.query(String.class)
			.list()
			.stream()
			.map(payload -> this.json.readValue(payload, RunEvidence.class))
			.toList();
	}

	public List<ReportEntry> report(String uid, OffsetDateTime from, OffsetDateTime until) {
		return this.jdbc
			.sql("""
					WITH selected AS (
					    SELECT payload::text AS payload, chain_index, previous_hash, evidence_hash
					    FROM run_evidence WHERE trial_uid = :uid AND finished_at >= :from AND finished_at < :until
					    ORDER BY finished_at, run_id LIMIT 501
					), sized AS (
					    SELECT *, count(*) OVER () > 500 OR sum(octet_length(payload)) OVER () > 8388608 AS oversized
					    FROM selected
					)
					SELECT CASE WHEN oversized THEN NULL ELSE payload END AS payload, chain_index, previous_hash, evidence_hash
					FROM sized ORDER BY chain_index
					""")
			.param("uid", uid)
			.param("from", from)
			.param("until", until)
			.query((row, number) -> {
				String payload = row.getString("payload");
				if (payload == null) {
					throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
							"Choose a shorter report date range");
				}
				return new ReportEntry(this.json.readValue(payload, RunEvidence.class), row.getLong("chain_index"),
						row.getString("previous_hash"), row.getString("evidence_hash"));
			})
			.list();
	}

	public record ReportEntry(RunEvidence evidence, long chainIndex, String previousHash, String evidenceHash) {
	}

	private record RunRow(RunEvidence evidence, String finishedAt) {
	}

	public static class EvidenceConflictException extends RuntimeException {

		public EvidenceConflictException() {
			super("Existing run evidence differs from the submitted verdict");
		}

	}

}
