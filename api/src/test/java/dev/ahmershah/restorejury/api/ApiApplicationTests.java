package dev.ahmershah.restorejury.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mockStatic;

@Testcontainers(disabledWithoutDocker = true)
class ApiApplicationTests {

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-bookworm");

	@Test
	void routesNormalArgumentsToTheApplicationServer() {
		try (var spring = mockStatic(SpringApplication.class)) {
			ApiApplication.main(new String[0]);
			ApiApplication.main(new String[] { "--server.port=0" });
			spring.verify(() -> SpringApplication.run(ApiApplication.class, new String[0]));
			spring.verify(() -> SpringApplication.run(ApiApplication.class, "--server.port=0"));
		}
	}

	@Test
	void reportsCliExitCodeForTamperedEvidenceAndAcceptsValidChain() {
		String[] args = arguments("verify");
		ApiApplication.main(args);
		var dataSource = new PGSimpleDataSource();
		dataSource.setUrl(postgres.getJdbcUrl());
		dataSource.setUser(postgres.getUsername());
		dataSource.setPassword(postgres.getPassword());
		var jdbc = JdbcClient.create(dataSource);
		var code = new AtomicInteger();
		jdbc.sql("UPDATE evidence_chain_head SET last_index = 1 WHERE singleton").update();
		try {
			ApiApplication.launch(args, code::set);
			assertEquals(1, code.get());
		}
		finally {
			jdbc.sql("UPDATE evidence_chain_head SET last_index = 0 WHERE singleton").update();
		}
	}

	@Test
	void deniesBearerAccessWhenTheOptionalReadTokenIsUnconfigured() throws Exception {
		try (var context = new SpringApplicationBuilder(ApiApplication.class).run(arguments("--server.port=0",
				"--restorejury.ingest.token=" + UUID.randomUUID(), "--restorejury.read.token="));
				var http = HttpClient.newHttpClient()) {
			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/trials"))
				.header("Authorization", "Bearer " + UUID.randomUUID())
				.build();
			assertEquals(401, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
		}
	}

	private String[] arguments(String... prefix) {
		var options = new ArrayList<>(List.of(prefix));
		options.addAll(List.of("--spring.datasource.url=" + postgres.getJdbcUrl(),
				"--spring.datasource.username=" + postgres.getUsername(),
				"--spring.datasource.password=" + postgres.getPassword(), "--spring.main.banner-mode=off",
				"--logging.level.root=WARN"));
		return options.toArray(String[]::new);
	}

}
