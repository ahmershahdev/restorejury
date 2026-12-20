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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

class NotificationDispatcherTests {

	@Test
	void rejectsUnsafeWebhookAndIncompleteSmtpConfiguration() {
		var outbox = mock(NotificationOutbox.class);
		var evidence = mock(EvidenceRepository.class);
		var json = JsonMapper.builder().build();
		var empty = new StaticListableBeanFactory().getBeanProvider(JavaMailSender.class);
		String secret = UUID.randomUUID().toString();
		for (String endpoint : List.of("relative", "//fixture.invalid", "https://user@fixture.invalid",
				"https://fixture.invalid/#fragment", "ftp://fixture.invalid", "http://fixture.invalid")) {
			assertThrows(IllegalArgumentException.class,
					() -> new NotificationDispatcher(outbox, evidence, json, empty, endpoint, secret, "", ""));
		}
		assertThrows(IllegalArgumentException.class, () -> new NotificationDispatcher(outbox, evidence, json, empty,
				"https://fixture.invalid", "short", "", ""));
		assertThrows(IllegalArgumentException.class, () -> new NotificationDispatcher(outbox, evidence, json, empty, "",
				"", "fixture@example.invalid", "sender@example.invalid"));
		var mail = new StaticListableBeanFactory(Map.of("mail", mock(JavaMailSender.class)))
			.getBeanProvider(JavaMailSender.class);
		assertThrows(IllegalArgumentException.class,
				() -> new NotificationDispatcher(outbox, evidence, json, mail, "", "", "fixture@example.invalid", ""));
		try (var secure = new NotificationDispatcher(outbox, evidence, json, empty, "https://fixture.invalid", secret,
				"", "")) {
			when(outbox.channels()).thenReturn(List.of());
			secure.dispatch();
		}
	}

	@Test
	void stopsDeliveryOnInterruptAndRetainsLeaseForRetry() {
		UUID id = UUID.randomUUID();
		var outbox = mock(NotificationOutbox.class);
		var evidence = mock(EvidenceRepository.class);
		var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		var run = new RunEvidence(id, trial, "run", Phase.Failed, "Fixture", null, "2026-12-20T09:00:00Z", List.of(),
				Map.of(), null);
		var delivery = new NotificationOutbox.Delivery(id, "webhook", Phase.Passed, 1, UUID.randomUUID());
		when(outbox.channels()).thenReturn(List.of("webhook"));
		when(outbox.claim("webhook")).thenReturn(Optional.of(delivery));
		when(evidence.find(id)).thenReturn(Optional.of(run));
		try (var dispatcher = new NotificationDispatcher(outbox, evidence, JsonMapper.builder().build(),
				new StaticListableBeanFactory().getBeanProvider(JavaMailSender.class), "http://127.0.0.1:1/notify",
				UUID.randomUUID().toString(), "", "")) {
			Thread.currentThread().interrupt();
			try {
				dispatcher.dispatch();
				assertTrue(Thread.currentThread().isInterrupted());
			}
			finally {
				Thread.interrupted();
			}
			verify(outbox, never()).delivered(delivery);
			verify(outbox, never()).retry(delivery, "InterruptedException");
		}
	}

	@Test
	void boundsDeliveriesPerChannelInEachPoll() {
		var outbox = mock(NotificationOutbox.class);
		var evidence = mock(EvidenceRepository.class);
		var mail = mock(JavaMailSender.class);
		var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		var run = new RunEvidence(UUID.randomUUID(), trial, "run", Phase.Failed, "Fixture", null,
				"2026-12-20T09:00:00Z", List.of(), Map.of(), null);
		var delivery = new NotificationOutbox.Delivery(run.id(), "email", Phase.Passed, 1, UUID.randomUUID());
		when(outbox.channels()).thenReturn(List.of("email"));
		when(outbox.claim("email")).thenReturn(Optional.of(delivery));
		when(evidence.find(run.id())).thenReturn(Optional.of(run));
		try (var dispatcher = new NotificationDispatcher(outbox, evidence, JsonMapper.builder().build(),
				new StaticListableBeanFactory(Map.of("mail", mail)).getBeanProvider(JavaMailSender.class), "", "",
				"fixture@example.invalid", "sender@example.invalid")) {
			dispatcher.dispatch();
		}
		verify(outbox, org.mockito.Mockito.times(10)).delivered(delivery);
	}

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
