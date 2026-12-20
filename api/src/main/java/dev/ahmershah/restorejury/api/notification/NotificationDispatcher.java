package dev.ahmershah.restorejury.api.notification;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import dev.ahmershah.restorejury.api.evidence.EvidenceRepository;
import dev.ahmershah.restorejury.core.Phase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatusCode;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class NotificationDispatcher implements AutoCloseable {

	private static final Logger LOGGER = LoggerFactory.getLogger(NotificationDispatcher.class);

	private final NotificationOutbox outbox;

	private final EvidenceRepository evidence;

	private final JsonMapper json;

	private final JavaMailSender mail;

	private final String recipient;

	private final String sender;

	private final URI webhook;

	private final byte[] secret;

	private final HttpClient http;

	public NotificationDispatcher(NotificationOutbox outbox, EvidenceRepository evidence, JsonMapper json,
			ObjectProvider<JavaMailSender> mail, @Value("${restorejury.notify.webhook:}") String webhook,
			@Value("${restorejury.notify.webhook-secret:${RESTOREJURY_NOTIFY_WEBHOOK_SECRET:}}") String secret,
			@Value("${restorejury.notify.email:}") String recipient,
			@Value("${restorejury.notify.email-from:${RESTOREJURY_NOTIFY_EMAIL_FROM:}}") String sender) {
		this.outbox = outbox;
		this.evidence = evidence;
		this.json = json;
		this.mail = mail.getIfAvailable();
		this.recipient = recipient;
		this.sender = sender;
		this.webhook = webhook.isBlank() ? null : URI.create(webhook);
		this.secret = secret.getBytes(StandardCharsets.UTF_8);
		if (this.webhook != null && (this.webhook.getHost() == null || this.webhook.getUserInfo() != null
				|| this.webhook.getFragment() != null
				|| !("https".equals(this.webhook.getScheme())
						|| ("http".equals(this.webhook.getScheme()) && this.webhook.getHost().equals("127.0.0.1")))
				|| this.secret.length < 32)) {
			throw new IllegalArgumentException("Configure an HTTPS webhook and a high-entropy signing secret");
		}
		if (!recipient.isBlank() && (this.mail == null || sender.isBlank())) {
			throw new IllegalArgumentException("Configure SMTP and the notification sender address");
		}
		this.http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER)
			.proxy(HttpClient.Builder.NO_PROXY)
			.build();
	}

	@Scheduled(fixedDelayString = "${restorejury.notify.poll:5s}")
	public void dispatch() {
		for (String channel : this.outbox.channels()) {
			for (int index = 0; index < 10; index++) {
				var claimed = this.outbox.claim(channel);
				if (claimed.isEmpty()) {
					break;
				}
				var delivery = claimed.orElseThrow();
				try {
					var run = this.evidence.find(delivery.runId()).orElseThrow();
					if (channel.equals("webhook")) {
						var event = new VerdictChange(run.id(), run.trial().uid(), run.trial().namespace(),
								run.trial().name(), delivery.previousVerdict(), run.verdict(), run.finishedAt());
						sendWebhook(delivery, this.json.writeValueAsString(event));
					}
					else {
						var message = new SimpleMailMessage();
						message.setFrom(this.sender);
						message.setTo(this.recipient);
						message.setSubject("RestoreJury verdict changed");
						message.setText("Database: %s/%s\nVerdict: %s → %s\nFinished (UTC): %s\nRun ID: %s".formatted(
								run.trial().namespace(), run.trial().name(), delivery.previousVerdict(), run.verdict(),
								run.finishedAt(), run.id()));
						this.mail.send(message);
					}
					this.outbox.delivered(delivery);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					return;
				}
				catch (Exception ex) {
					LOGGER.warn("Notification for run {} on {} will retry ({})", delivery.runId(), channel,
							ex.getClass().getSimpleName());
					this.outbox.retry(delivery, ex.getClass().getSimpleName());
				}
			}
		}
	}

	private record VerdictChange(UUID runId, String trialUid, String namespace, String trialName, Phase previousVerdict,
			Phase verdict, String finishedAt) {
	}

	private void sendWebhook(NotificationOutbox.Delivery delivery, String payload) throws Exception {
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(this.secret, "HmacSHA256"));
		String signature = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
		var request = HttpRequest.newBuilder(this.webhook)
			.timeout(Duration.ofSeconds(10))
			.header("Content-Type", "application/json")
			.header("X-RestoreJury-Event-Id", delivery.runId().toString())
			.header("X-RestoreJury-Signature", "sha256=" + signature)
			.POST(HttpRequest.BodyPublishers.ofString(payload))
			.build();
		int status = this.http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
		if (!HttpStatusCode.valueOf(status).is2xxSuccessful()) {
			throw new IOException("Webhook delivery failed");
		}
	}

	@Override
	public void close() {
		this.http.close();
	}

}
