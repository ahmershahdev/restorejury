package dev.ahmershah.restorejury.operator.evidence;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpEvidencePublisherTests {

	@Test
	void sendsBearerAuthenticatedEvidenceAndRequiresAcknowledgement() throws Exception {
		String token = UUID.randomUUID().toString();
		var captured = new AtomicReference<RunEvidence>();
		var response = new AtomicInteger(201);
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/evidence", exchange -> {
			if (!("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
				exchange.sendResponseHeaders(401, -1);
			}
			else {
				captured.set(new KubernetesSerialization().unmarshal(exchange.getRequestBody(), RunEvidence.class));
				exchange.sendResponseHeaders(response.get(), -1);
			}
			exchange.close();
		});
		server.start();
		try (var publisher = new HttpEvidencePublisher(
				"http://127.0.0.1:" + server.getAddress().getPort() + "/evidence", token)) {
			var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
			var evidence = new RunEvidence(UUID.randomUUID(), trial, "run-1", Phase.Passed, "Fixture verdict", null,
					"2026-12-20T09:00:00Z", List.of(), Map.of(), null);
			publisher.publish(evidence);
			assertEquals(evidence, captured.get());
			response.set(204);
			publisher.publish(evidence);
			response.set(503);
			assertThrows(IOException.class, () -> publisher.publish(evidence));
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	void rejectsIncompleteConfiguration() {
		try (var disabled = new HttpEvidencePublisher("", "")) {
			assertFalse(disabled.enabled());
		}
		assertThrows(IllegalArgumentException.class, () -> new HttpEvidencePublisher("http://localhost", ""));
		String token = UUID.randomUUID().toString();
		for (String endpoint : List.of("", "file:///tmp/fixture", "ftp://localhost", "https://user@localhost",
				"https://localhost/#fragment", "https://localhost/?secret=value")) {
			assertThrows(IllegalArgumentException.class, () -> new HttpEvidencePublisher(endpoint, token));
		}
		try (var secure = new HttpEvidencePublisher("https://localhost/evidence", token)) {
			assertTrue(secure.enabled());
		}
	}

	@Test
	void distinguishesInterruptedPublicationAndPreservesInterruptFlag() throws Exception {
		var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		var evidence = new RunEvidence(UUID.randomUUID(), trial, "run", Phase.Passed, "Fixture", null,
				"2026-12-20T09:00:00Z", List.of(), Map.of(), null);
		try (var publisher = new HttpEvidencePublisher("http://127.0.0.1:1/evidence", UUID.randomUUID().toString())) {
			Thread.currentThread().interrupt();
			try {
				assertEquals("Evidence publication interrupted",
						assertThrows(IOException.class, () -> publisher.publish(evidence)).getMessage());
				assertTrue(Thread.currentThread().isInterrupted());
			}
			finally {
				Thread.interrupted();
			}
		}
	}

}
