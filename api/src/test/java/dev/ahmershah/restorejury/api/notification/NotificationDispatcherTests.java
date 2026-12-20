package dev.ahmershah.restorejury.api.notification;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.sun.net.httpserver.HttpServer;
import dev.ahmershah.restorejury.api.evidence.EvidenceRepository;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationDispatcherTests {

	@Test
	void signsWebhookRetriesFailuresAndSendsSmtpNotification() throws Exception {
		UUID id = UUID.randomUUID();
		String secret = UUID.randomUUID().toString();
		var body = new AtomicReference<byte[]>();
		var signature = new AtomicReference<String>();
		var eventId = new AtomicReference<String>();
		var calls = new AtomicInteger();
		var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		http.createContext("/notify", exchange -> {
			body.set(exchange.getRequestBody().readAllBytes());
			signature.set(exchange.getRequestHeaders().getFirst("X-RestoreJury-Signature"));
			eventId.set(exchange.getRequestHeaders().getFirst("X-RestoreJury-Event-Id"));
			exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 204, -1);
			exchange.close();
		});
		http.start();
		var smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
		smtp.start();
		try {
			var mail = new JavaMailSenderImpl();
			mail.setHost("127.0.0.1");
			mail.setPort(smtp.getSmtp().getPort());
			var beans = new StaticListableBeanFactory(Map.of("mail", mail));
			var outbox = mock(NotificationOutbox.class);
			var evidence = mock(EvidenceRepository.class);
			var trial = new RunEvidence.Trial("fixture", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC",
					300);
			when(evidence.find(id)).thenReturn(Optional.of(new RunEvidence(id, trial, "run", Phase.Failed, "Fixture",
					null, "2026-12-20T09:00:00Z", List.of(), Map.of(), null)));
			var first = new NotificationOutbox.Delivery(id, "webhook", Phase.Passed, 1, UUID.randomUUID());
			var retry = new NotificationOutbox.Delivery(id, "webhook", Phase.Passed, 2, UUID.randomUUID());
			var email = new NotificationOutbox.Delivery(id, "email", Phase.Passed, 1, UUID.randomUUID());
			when(outbox.channels()).thenReturn(List.of("webhook", "email"));
			when(outbox.claim("webhook")).thenReturn(Optional.of(first), Optional.empty(), Optional.of(retry),
					Optional.empty());
			when(outbox.claim("email")).thenReturn(Optional.of(email), Optional.empty());
			try (var dispatcher = new NotificationDispatcher(outbox, evidence, JsonMapper.builder().build(),
					beans.getBeanProvider(JavaMailSender.class),
					"http://127.0.0.1:" + http.getAddress().getPort() + "/notify", secret, "fixture@example.invalid",
					"restorejury@example.invalid")) {
				dispatcher.dispatch();
				dispatcher.dispatch();
			}
			verify(outbox).retry(first, "IOException");
			verify(outbox).delivered(retry);
			verify(outbox).delivered(email);
			var mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			assertEquals("sha256=" + HexFormat.of().formatHex(mac.doFinal(body.get())), signature.get());
			assertEquals(id.toString(), eventId.get());
			assertTrue(smtp.waitForIncomingEmail(5000, 1));
			assertTrue(smtp.getReceivedMessages()[0].getContent().toString().contains("Passed → Failed"));
		}
		finally {
			smtp.stop();
			http.stop(0);
		}
	}

}
