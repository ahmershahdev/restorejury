package dev.ahmershah.restorejury.api.evidence;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.ahmershah.restorejury.api.security.SecurityConfiguration;
import dev.ahmershah.restorejury.api.metrics.EvidenceMetrics;
import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EvidenceIngestionTests {

	private static final String TOKEN = UUID.randomUUID().toString();

	private static final String READ_TOKEN = UUID.randomUUID().toString();

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-bookworm");

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", postgres::getJdbcUrl);
		registry.add("spring.datasource.username", postgres::getUsername);
		registry.add("spring.datasource.password", postgres::getPassword);
		registry.add("restorejury.ingest.token", () -> TOKEN);
		registry.add("restorejury.read.token", () -> READ_TOKEN);
		registry.add("restorejury.rate.integrity", () -> 1);
	}

	@LocalServerPort
	int port;

	@Autowired
	EvidenceRepository repository;

	@Autowired
	EvidenceVerifier verifier;

	@Autowired
	EvidenceMetrics metrics;

	@Autowired
	JsonMapper json;

	@Test
	void appliesRateLimitBeforeExpensiveEndpointAuthorization() throws Exception {
		assertEquals(401, get("/api/v1/integrity/verify", null).statusCode());
		var limited = get("/api/v1/integrity/verify", null);
		assertEquals(429, limited.statusCode());
		assertTrue(limited.headers().firstValue("Retry-After").isPresent());
		assertEquals("no-store", limited.headers().firstValue("Cache-Control").orElseThrow());
	}

	@Test
	void authenticatesAndStoresImmutableEvidence() throws Exception {
		UUID id = UUID.randomUUID();
		var evidence = EvidenceRepositoryTests.evidence(id, Phase.Passed);
		String body = this.json.writeValueAsString(evidence);
		assertTrue(!this.json.readTree(body).has("events"));
		assertEquals(401, post(body, null));
		assertEquals(401, post(body, UUID.randomUUID().toString()));
		assertEquals(401, post(body, READ_TOKEN));
		assertTrue(this.repository.find(id).isEmpty());
		assertEquals(201, post(body, TOKEN));
		assertEquals(204, post(body, TOKEN));
		assertEquals(409,
				post(this.json.writeValueAsString(EvidenceRepositoryTests.evidence(id, Phase.Failed)), TOKEN));
		assertEquals(evidence, this.repository.find(id).orElseThrow());
	}

	@Test
	void preservesTimestampedActivityAndHashChain() throws Exception {
		var trial = new RunEvidence.Trial(UUID.randomUUID().toString(), "default", "activity", 1, "PostgreSQL", "18",
				null, "UTC", 300);
		var event = new RunEvidence.Event("2026-12-20T09:00:00Z", Phase.Passed, "<script>fixture</script>");
		var evidence = new RunEvidence(UUID.randomUUID(), trial, "activity-run", Phase.Passed, "Fixture", null,
				"2026-12-20T09:00:00Z", List.of(), Map.of(), null, List.of(event));
		String body = this.json.writeValueAsString(evidence);
		assertEquals(201, post(body, TOKEN));
		assertEquals(204, post(body, TOKEN));
		assertEquals(evidence, this.repository.find(evidence.id()).orElseThrow());
		var run = this.json.readTree(get("/api/v1/runs/" + evidence.id(), READ_TOKEN).body());
		assertEquals(event.message(), run.get("events").get(0).get("message").asString());
		assertTrue(this.verifier.verify().valid());
		var report = get("/api/v1/reports/" + trial.uid() + "?from=2026-12-20&to=2026-12-20&format=html", READ_TOKEN);
		assertTrue(report.body().contains("&lt;script&gt;fixture&lt;/script&gt;"));
	}

	@Test
	void paginatesRunsAndTrialsWithStableKeysAndIsolatedReadAuthority() throws Exception {
		String uid = UUID.randomUUID().toString();
		var trial = new RunEvidence.Trial(uid, "default", "accounts-" + uid, 1, "PostgreSQL", "18", null, "UTC", 300);
		var ids = new HashSet<String>();
		for (int i = 0; i < 3; i++) {
			UUID id = UUID.randomUUID();
			ids.add(id.toString());
			this.repository.save(new RunEvidence(id, trial, "run-" + i, i == 0 ? Phase.Failed : Phase.Passed, "Fixture",
					null, "2026-12-20T09:00:05.123456789Z", List.of(), Map.of("Restoring", 200L), null));
		}
		String path = "/api/v1/runs?limit=1&trialUid=" + uid;
		assertEquals(401, get(path, null).statusCode());
		assertEquals(401, get(path, TOKEN).statusCode());
		String cursor = null;
		for (int i = 0; i < 3; i++) {
			var response = get(path + (cursor == null ? "" : "&cursor=" + cursor), READ_TOKEN);
			assertEquals(200, response.statusCode());
			var page = this.json.readTree(response.body());
			assertEquals(1, page.get("items").size());
			assertTrue(ids.remove(page.get("items").get(0).get("id").asString()));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
		}
		assertTrue(ids.isEmpty());
		assertNull(cursor);
		var verdicts = this.json
			.readTree(get("/api/v1/verdicts?trialUid=" + uid + "&verdict=Passed", READ_TOKEN).body());
		assertEquals(2, verdicts.get("items").size());
		var summary = this.json.readTree(get("/api/v1/trials/" + uid, READ_TOKEN).body());
		assertEquals(uid, summary.get("trial").get("uid").asString());
		assertEquals(200L, summary.get("recoveryTimeMillis").asLong());
		assertEquals(200, get("/api/v1/runs/" + summary.get("lastRunId").asString(), READ_TOKEN).statusCode());
		assertEquals(404, get("/api/v1/runs/" + UUID.randomUUID(), READ_TOKEN).statusCode());
		var other = new RunEvidence.Trial(UUID.randomUUID().toString(), "default", "other-" + uid, 1, "MySQL", "8.4",
				null, "UTC", 300);
		this.repository.save(new RunEvidence(UUID.randomUUID(), other, "run-other", Phase.Passed, "Fixture", null,
				"2026-12-20T09:00:06Z", List.of(), Map.of(), null));
		var inventory = this.json.readTree(get("/api/v1/trials?limit=1", READ_TOKEN).body());
		String next = inventory.get("nextCursor").isNull() ? null : inventory.get("nextCursor").asString();
		assertNotNull(next);
		var second = this.json.readTree(get("/api/v1/trials?limit=1&cursor=" + next, READ_TOKEN).body());
		assertEquals(1, second.get("items").size());
		assertNotEquals(inventory.get("items").get(0).get("trial").get("uid").asString(),
				second.get("items").get(0).get("trial").get("uid").asString());
		assertEquals(400, get("/api/v1/runs?limit=101", READ_TOKEN).statusCode());
		assertEquals(400, get("/api/v1/runs?cursor=invalid", READ_TOKEN).statusCode());
		assertEquals(400, get("/api/v1/runs?verdict=Checking", READ_TOKEN).statusCode());
		String escaped = URLEncoder.encode("x' OR 1=1 --", StandardCharsets.UTF_8);
		assertEquals(0,
				this.json.readTree(get("/api/v1/runs?trialUid=" + escaped, READ_TOKEN).body()).get("items").size());
		assertTrue(this.verifier.verify().valid());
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

	@Test
	void servesTheVersionedOpenApiContractToReaders() throws Exception {
		assertEquals(401, get("/api/v1/openapi.yaml", TOKEN).statusCode());
		var response = get("/api/v1/openapi.yaml", READ_TOKEN);
		assertEquals(200, response.statusCode());
		assertTrue(response.headers().firstValue("Content-Type").orElseThrow().contains("application/yaml"));
		assertTrue(response.body().startsWith("openapi: 3.1.2"));
		for (String path : List.of("/api/v1/trials:", "/api/v1/runs:", "/api/v1/verdicts:", "/internal/v1/evidence:")) {
			assertTrue(response.body().contains(path));
		}
	}

	@Test
	void reportsDatabaseEvidenceForInclusiveUtcDatesAndEscapesHtml() throws Exception {
		String uid = UUID.randomUUID().toString();
		var trial = new RunEvidence.Trial(uid, "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		for (String finished : List.of("2026-12-19T23:59:59Z", "2026-12-20T00:00:00Z", "2026-12-20T23:59:59Z",
				"2026-12-21T00:00:00Z")) {
			this.repository.save(new RunEvidence(UUID.randomUUID(), trial, "report", Phase.Passed,
					"<script>alert(1)</script>", null, finished, List.of(), Map.of("Restoring", 300L), null));
		}
		String path = "/api/v1/reports/" + uid + "?from=2026-12-20&to=2026-12-20";
		assertEquals(401, get(path, null).statusCode());
		var response = get(path, READ_TOKEN);
		assertEquals(200, response.statusCode());
		assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
		var report = this.json.readTree(response.body());
		assertEquals(2, report.get("entries").size());
		assertEquals(2L, report.get("passed").asLong());
		assertTrue(report.get("chain").get("valid").asBoolean());
		assertEquals(64, report.get("entries").get(0).get("evidenceHash").asString().length());
		var html = get(path + "&format=html", READ_TOKEN);
		assertEquals(200, html.statusCode());
		assertTrue(html.body().contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
		assertTrue(!html.body().contains("<script>"));
		String csp = html.headers().firstValue("Content-Security-Policy").orElseThrow();
		String nonce = csp.split("'nonce-")[1].split("'")[0];
		assertTrue(html.body().contains("nonce=\"" + nonce + "\""));
		assertNotEquals(csp,
				get(path + "&format=html", READ_TOKEN).headers().firstValue("Content-Security-Policy").orElseThrow());
		assertEquals(400, get(path + "&format=xml", READ_TOKEN).statusCode());
		assertEquals(400, get(path.replace("from=2026-12-20", "from=2026-12-21"), READ_TOKEN).statusCode());
		assertEquals(404, get(path.replace(uid, UUID.randomUUID().toString()), READ_TOKEN).statusCode());
		var empty = this.json.readTree(get(path.replace("2026-12-20", "2026-12-22"), READ_TOKEN).body());
		assertEquals(0, empty.get("entries").size());
	}

	@Test
	void rejectsReportsOverTheEvidenceSizeLimit() throws Exception {
		String uid = UUID.randomUUID().toString();
		var trial = new RunEvidence.Trial(uid, "default", "large", 1, "PostgreSQL", "18", null, "UTC", 300);
		var check = new CheckResult("large", Phase.Passed, "x".repeat(480_000), 10);
		for (int i = 0; i < 18; i++) {
			this.repository.save(new RunEvidence(UUID.randomUUID(), trial, "report", Phase.Passed, "Fixture", null,
					"2026-12-20T00:00:00Z", List.of(check), Map.of(), null));
		}
		assertEquals(413, get("/api/v1/reports/" + uid + "?from=2026-12-20&to=2026-12-20", READ_TOKEN).statusCode());
	}

	@Test
	void servesTheProductionDashboardWithFreshCspAndVersionedAssetCaching() throws Exception {
		var homepage = get("/", null);
		assertEquals(200, homepage.statusCode());
		String csp = homepage.headers().firstValue("Content-Security-Policy").orElseThrow();
		String nonce = csp.split("'nonce-")[1].split("'")[0];
		assertTrue(homepage.body().contains("nonce=\"" + nonce + "\""));
		assertTrue(!homepage.body().contains("__RESTOREJURY_NONCE__"));
		assertTrue(csp.contains("'strict-dynamic'"));
		assertEquals("no-store", homepage.headers().firstValue("Cache-Control").orElseThrow());
		assertNotEquals(csp, get("/", null).headers().firstValue("Content-Security-Policy").orElseThrow());
		var privatePage = get("/dashboard", null);
		assertEquals(200, privatePage.statusCode());
		assertEquals("noindex, nofollow", privatePage.headers().firstValue("X-Robots-Tag").orElseThrow());
		assertTrue(privatePage.body().contains("BreadcrumbList"));
		var runPage = get("/runs/" + UUID.randomUUID(), null);
		assertEquals(200, runPage.statusCode());
		assertEquals("noindex, nofollow", runPage.headers().firstValue("X-Robots-Tag").orElseThrow());
		assertTrue(runPage.body().contains("Run evidence"));
		String assetPath = homepage.body().split("src=\"/assets/")[1].split("\"")[0];
		var asset = get("/assets/" + assetPath, null);
		assertEquals(200, asset.statusCode());
		String cache = asset.headers().firstValue("Cache-Control").orElseThrow();
		assertTrue(cache.contains("max-age=31536000"));
		assertTrue(cache.contains("immutable"));
		String stylesheet = homepage.body().split("href=\"/assets/")[1].split("\"")[0];
		var css = get("/assets/" + stylesheet, null);
		assertEquals(200, css.statusCode());
		assertTrue(!css.body().contains("data:font"));
		for (String file : List.of("/favicon.svg", "/robots.txt", "/sitemap.xml", "/llms.txt", "/llms-full.txt")) {
			var publicFile = get(file, null);
			assertEquals(200, publicFile.statusCode());
			assertTrue(publicFile.headers().firstValue("Cache-Control").orElseThrow().contains("max-age=900"));
		}
		assertEquals(401, get("/api/v1/trials", null).statusCode());
	}

	@Test
	void exposesAuthenticatedPrometheusMetrics() throws Exception {
		String uid = UUID.randomUUID().toString();
		var trial = new RunEvidence.Trial(uid, "default", "scheduled", 1, "PostgreSQL", "18", "* * * * *", "UTC", 60);
		this.repository.save(new RunEvidence(UUID.randomUUID(), trial, "run-metrics", Phase.Failed, "fixture", null,
				"2020-01-01T00:00:00Z", List.of(), Map.of("Restoring", 1000L),
				new RunEvidence.DataAge("2019-12-31T00:00:00Z", 86400)));
		this.metrics.refresh();
		assertEquals(401, get("/actuator/prometheus", null).statusCode());
		assertEquals(401, get("/actuator/prometheus", TOKEN).statusCode());
		var response = get("/actuator/prometheus", READ_TOKEN);
		assertEquals(200, response.statusCode());
		assertTrue(response.body()
			.lines()
			.anyMatch(line -> line.startsWith("restorejury_trial_overdue{") && line.contains(uid)
					&& line.endsWith(" 1.0")));
		assertTrue(response.body().contains("restorejury_trial_last_verdict"));
		assertTrue(response.body().contains("restorejury_trial_data_age_seconds"));
		assertTrue(response.body().contains("restorejury_trial_recovery_duration_seconds"));
		assertEquals(200, get("/actuator/health", null).statusCode());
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

	private HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path)).GET();
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		try (var client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

}
