package dev.ahmershah.restorejury.api.notification;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.ahmershah.restorejury.core.Phase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationOutbox {

	private final JdbcClient jdbc;

	private final List<String> channels;

	public NotificationOutbox(JdbcClient jdbc, @Value("${restorejury.notify.webhook:}") String webhook,
			@Value("${restorejury.notify.email:}") String email) {
		this.jdbc = jdbc;
		var configured = new ArrayList<String>();
		if (!webhook.isBlank()) {
			configured.add("webhook");
		}
		if (!email.isBlank()) {
			configured.add("email");
		}
		this.channels = List.copyOf(configured);
	}

	public List<String> channels() {
		return this.channels;
	}

	public void enqueueIfChanged(UUID runId) {
		for (String channel : this.channels) {
			this.jdbc.sql("""
					INSERT INTO notification_outbox (run_id, channel, trial_uid, chain_index, previous_verdict)
					SELECT latest.run_id, :channel, latest.trial_uid, latest.chain_index, previous.verdict
					FROM run_evidence latest CROSS JOIN LATERAL (
					    SELECT verdict, finished_at, run_id FROM run_evidence
					    WHERE trial_uid = latest.trial_uid AND run_id <> latest.run_id
					    ORDER BY finished_at DESC, run_id DESC LIMIT 1
					) previous
					WHERE latest.run_id = :run AND latest.verdict <> previous.verdict
					  AND (latest.finished_at, latest.run_id) > (previous.finished_at, previous.run_id)
					ON CONFLICT (run_id, channel) DO NOTHING
					""").param("channel", channel).param("run", runId).update();
		}
	}

	public Optional<Delivery> claim(String channel) {
		UUID lease = UUID.randomUUID();
		return this.jdbc
			.sql("""
					WITH candidate AS (
					    SELECT pending.run_id, pending.channel FROM notification_outbox pending
					    WHERE pending.channel = :channel AND pending.delivered_at IS NULL AND pending.available_at <= now()
					      AND (pending.lease_until IS NULL OR pending.lease_until <= now())
					      AND NOT EXISTS (SELECT 1 FROM notification_outbox earlier WHERE earlier.channel = pending.channel
					          AND earlier.trial_uid = pending.trial_uid AND earlier.chain_index < pending.chain_index
					          AND earlier.delivered_at IS NULL)
					    ORDER BY pending.available_at, pending.chain_index LIMIT 1 FOR UPDATE SKIP LOCKED
					)
					UPDATE notification_outbox delivery SET lease_token = :lease, lease_until = now() + interval '2 minutes',
					    attempts = attempts + 1 FROM candidate
					WHERE delivery.run_id = candidate.run_id AND delivery.channel = candidate.channel
					RETURNING delivery.run_id, delivery.channel, delivery.previous_verdict, delivery.attempts, delivery.lease_token
					""")
			.param("channel", channel)
			.param("lease", lease)
			.query((row, number) -> new Delivery(row.getObject("run_id", UUID.class), row.getString("channel"),
					Phase.valueOf(row.getString("previous_verdict")), row.getInt("attempts"),
					row.getObject("lease_token", UUID.class)))
			.optional();
	}

	public boolean delivered(Delivery delivery) {
		return this.jdbc
			.sql("""
					UPDATE notification_outbox SET delivered_at = now(), lease_token = NULL, lease_until = NULL, last_error = NULL
					WHERE run_id = :run AND channel = :channel AND lease_token = :lease
					""")
			.param("run", delivery.runId())
			.param("channel", delivery.channel())
			.param("lease", delivery.lease())
			.update() == 1;
	}

	public boolean retry(Delivery delivery, String error) {
		long delay = Math.min(3600, 5L << Math.min(delivery.attempts() - 1, 10));
		return this.jdbc.sql("""
				UPDATE notification_outbox SET available_at = now() + make_interval(secs => :delay),
				    lease_token = NULL, lease_until = NULL, last_error = :error
				WHERE run_id = :run AND channel = :channel AND lease_token = :lease
				""")
			.param("delay", delay)
			.param("error", error.length() > 100 ? error.substring(0, 100) : error)
			.param("run", delivery.runId())
			.param("channel", delivery.channel())
			.param("lease", delivery.lease())
			.update() == 1;
	}

	public record Delivery(UUID runId, String channel, Phase previousVerdict, int attempts, UUID lease) {
	}

}
