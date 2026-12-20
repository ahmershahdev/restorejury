package dev.ahmershah.restorejury.api.evidence;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import dev.ahmershah.restorejury.api.security.SecurityConfiguration;
import dev.ahmershah.restorejury.core.Phase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EvidenceIngestionTests {

	private static final String TOKEN = UUID.randomUUID().toString();

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-bookworm");

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", postgres::getJdbcUrl);
		registry.add("spring.datasource.username", postgres::getUsername);
		registry.add("spring.datasource.password", postgres::getPassword);
		registry.add("restorejury.ingest.token", () -> TOKEN);
	}

	@LocalServerPort
	int port;

	@Autowired
	EvidenceRepository repository;

	@Autowired
	JsonMapper json;

	@Test
	void authenticatesAndStoresImmutableEvidence() throws Exception {
		UUID id = UUID.randomUUID();
		var evidence = EvidenceRepositoryTests.evidence(id, Phase.Passed);
		String body = this.json.writeValueAsString(evidence);
		assertEquals(401, post(body, null));
		assertEquals(401, post(body, UUID.randomUUID().toString()));
		assertTrue(this.repository.find(id).isEmpty());
		assertEquals(201, post(body, TOKEN));
		assertEquals(204, post(body, TOKEN));
		assertEquals(409,
				post(this.json.writeValueAsString(EvidenceRepositoryTests.evidence(id, Phase.Failed)), TOKEN));
		assertEquals(evidence, this.repository.find(id).orElseThrow());
	}

	@Test
	void rejectsInvalidAndOversizedBodies() throws Exception {
		assertEquals(400, post("{", TOKEN));
		assertEquals(400, post("null", TOKEN));
		assertEquals(413, post(" ".repeat(512 * 1024 + 1), TOKEN));
		String invalid = this.json.writeValueAsString(EvidenceRepositoryTests.evidence(UUID.randomUUID(), Phase.Passed))
			.replace("\"Passed\"", "\"Restoring\"");
		assertEquals(400, post(invalid, TOKEN));
	}

	private int post(String body, String token) throws IOException, InterruptedException {
		var request = HttpRequest
			.newBuilder(URI.create("http://127.0.0.1:" + this.port + SecurityConfiguration.INGEST_PATH))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
		}
	}

}
