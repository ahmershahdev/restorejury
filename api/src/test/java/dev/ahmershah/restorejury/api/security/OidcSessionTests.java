package dev.ahmershah.restorejury.api.security;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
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
class OidcSessionTests {

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-bookworm");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String CLIENT = "restorejury-fixture";

	private static final String READ_TOKEN = UUID.randomUUID().toString();

	private static final String INGEST_TOKEN = UUID.randomUUID().toString();

	private static LocalIssuer issuer;

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry registry) throws Exception {
		issuer = new LocalIssuer();
		registry.add("spring.datasource.url", postgres::getJdbcUrl);
		registry.add("spring.datasource.username", postgres::getUsername);
		registry.add("spring.datasource.password", postgres::getPassword);
		registry.add("restorejury.ingest.token", () -> INGEST_TOKEN);
		registry.add("restorejury.read.token", () -> READ_TOKEN);
		registry.add("server.servlet.session.cookie.secure", () -> false);
		registry.add("spring.security.oauth2.client.registration.restorejury.client-id", () -> CLIENT);
		registry.add("spring.security.oauth2.client.registration.restorejury.client-secret", () -> "fixture-secret");
		registry.add("spring.security.oauth2.client.registration.restorejury.scope", () -> "openid");
		registry.add("spring.security.oauth2.client.provider.restorejury.issuer-uri", () -> issuer.origin);
	}

	@AfterAll
	static void stopIssuer() {
		if (issuer != null) {
			issuer.server.stop(0);
		}
	}

	@LocalServerPort
	int port;

	@Test
	void grantsOnlyConfiguredRolesAndEnforcesSessionCsrf() throws Exception {
		try (var anonymous = client(); var viewer = client(); var operator = client(); var unassigned = client()) {
			assertEquals(401, request(anonymous, "/api/v1/trials", null, false).statusCode());
			assertEquals(200,
					anonymous
						.send(HttpRequest.newBuilder(url("/api/v1/trials"))
							.header("Authorization", "Bearer " + READ_TOKEN)
							.build(), HttpResponse.BodyHandlers.ofString())
						.statusCode());
			login(viewer, "restorejury-viewer");
			var viewerSession = JSON.readTree(request(viewer, "/session", null, false).body());
			assertEquals("viewer", viewerSession.get("role").asString());
			assertEquals(200, request(viewer, "/api/v1/trials", null, false).statusCode());
			assertEquals(403,
					request(viewer, "/api/v1/integrity/verify", viewerSession.get("csrfToken").asString(), true)
						.statusCode());
			login(unassigned, "another-group");
			assertEquals(403, request(unassigned, "/api/v1/trials", null, false).statusCode());
			login(operator, "restorejury-operator");
			var operatorSession = JSON.readTree(request(operator, "/session", null, false).body());
			assertEquals("operator", operatorSession.get("role").asString());
			String csrf = operatorSession.get("csrfToken").asString();
			assertEquals(200, request(operator, "/api/v1/trials", null, false).statusCode());
			assertEquals(403, request(operator, "/api/v1/integrity/verify", null, true).statusCode());
			var verification = request(operator, "/api/v1/integrity/verify", csrf, true);
			assertEquals(200, verification.statusCode());
			assertTrue(JSON.readTree(verification.body()).get("valid").asBoolean());
			assertEquals(401, request(operator, SecurityConfiguration.INGEST_PATH, csrf, true).statusCode());
			assertEquals(403, request(operator, "/logout", null, true).statusCode());
			assertEquals(204, request(operator, "/logout", csrf, true).statusCode());
			assertEquals(401, request(operator, "/api/v1/trials", null, false).statusCode());
		}
	}

	private void login(HttpClient client, String group) throws Exception {
		issuer.group = group;
		assertEquals(200, request(client, "/oauth2/authorization/restorejury", null, false).statusCode());
	}

	private static HttpClient client() {
		return HttpClient.newBuilder()
			.cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();
	}

	private URI url(String path) {
		return URI.create("http://127.0.0.1:" + this.port + path);
	}

	private HttpResponse<String> request(HttpClient client, String path, String csrf, boolean post) throws Exception {
		var request = HttpRequest.newBuilder(url(path));
		if (csrf != null) {
			request.header("X-CSRF-TOKEN", csrf);
		}
		if (post) {
			request.POST(HttpRequest.BodyPublishers.noBody());
		}
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static final class LocalIssuer {

		private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

		private final String origin = "http://127.0.0.1:" + this.server.getAddress().getPort();

		private final RSAKey key = new RSAKeyGenerator(2048).keyID("fixture").generate();

		private final Map<String, JWTClaimsSet> grants = new ConcurrentHashMap<>();

		private volatile String group;

		LocalIssuer() throws Exception {
			this.server.createContext("/.well-known/openid-configuration",
					exchange -> respond(exchange,
							Map.of("issuer", this.origin, "authorization_endpoint", this.origin + "/authorize",
									"token_endpoint", this.origin + "/token", "jwks_uri", this.origin + "/jwks",
									"response_types_supported", List.of("code"), "subject_types_supported",
									List.of("public"), "id_token_signing_alg_values_supported", List.of("RS256"))));
			this.server.createContext("/jwks",
					exchange -> respond(exchange, new JWKSet(this.key.toPublicJWK()).toJSONObject()));
			this.server.createContext("/authorize", exchange -> {
				var params = parameters(exchange.getRequestURI().getRawQuery());
				String code = UUID.randomUUID().toString();
				Instant now = Instant.now();
				this.grants.put(code,
						new JWTClaimsSet.Builder().issuer(this.origin)
							.subject("fixture-user")
							.audience(CLIENT)
							.issueTime(Date.from(now))
							.expirationTime(Date.from(now.plusSeconds(300)))
							.claim("nonce", params.get("nonce"))
							.claim("groups", List.of(this.group))
							.build());
				exchange.getResponseHeaders()
					.set("Location", params.get("redirect_uri") + "?code=" + code + "&state="
							+ URLEncoder.encode(params.get("state"), StandardCharsets.UTF_8));
				exchange.sendResponseHeaders(302, -1);
				exchange.close();
			});
			this.server.createContext("/token", exchange -> {
				try {
					var params = parameters(
							new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
					var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("fixture").build(),
							this.grants.remove(params.get("code")));
					token.sign(new RSASSASigner(this.key));
					respond(exchange, Map.of("access_token", "fixture-access", "token_type", "Bearer", "expires_in",
							300, "id_token", token.serialize()));
				}
				catch (Exception ex) {
					exchange.sendResponseHeaders(400, -1);
					exchange.close();
				}
			});
			this.server.start();
		}

		private static Map<String, String> parameters(String query) {
			var values = new HashMap<String, String>();
			for (String pair : query.split("&")) {
				String[] parts = pair.split("=", 2);
				values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
			}
			return values;
		}

		private static void respond(HttpExchange exchange, Map<String, ?> body) throws IOException {
			byte[] bytes = JSON.writeValueAsBytes(body);
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, bytes.length);
			try (var output = exchange.getResponseBody()) {
				output.write(bytes);
			}
		}

	}

}
