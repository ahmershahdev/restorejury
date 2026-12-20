package dev.ahmershah.restorejury.api.evidence;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
class EvidenceRepositoryTests {

	@Container
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-bookworm");

	private static EvidenceRepository repository;

	@BeforeAll
	static void migrate() {
		var dataSource = new PGSimpleDataSource();
		dataSource.setUrl(postgres.getJdbcUrl());
		dataSource.setUser(postgres.getUsername());
		dataSource.setPassword(postgres.getPassword());
		Flyway.configure().dataSource(dataSource).load().migrate();
		repository = new EvidenceRepository(JdbcClient.create(dataSource), JsonMapper.builder().build());
	}

	@Test
	void storesImmutableEvidenceAndRejectsAConflictingRetry() {
		UUID id = UUID.randomUUID();
		RunEvidence original = evidence(id, Phase.Passed);
		assertTrue(repository.save(original));
		assertEquals(original, repository.find(id).orElseThrow());
		assertFalse(repository.save(original));
		assertThrows(EvidenceRepository.EvidenceConflictException.class,
				() -> repository.save(evidence(id, Phase.Error)));
		assertEquals(original, repository.find(id).orElseThrow());
		assertTrue(repository.find(UUID.randomUUID()).isEmpty());
	}

	@Test
	void concurrentRetriesCreateOnlyOneRecord() throws Exception {
		RunEvidence evidence = evidence(UUID.randomUUID(), Phase.Failed);
		Callable<Boolean> save = () -> repository.save(evidence);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var outcomes = executor.invokeAll(List.of(save, save, save));
			int inserts = 0;
			for (var outcome : outcomes) {
				if (outcome.get()) {
					inserts++;
				}
			}
			assertEquals(1, inserts);
		}
		assertEquals(evidence, repository.find(evidence.id()).orElseThrow());
	}

	private static RunEvidence evidence(UUID id, Phase phase) {
		var trial = new RunEvidence.Trial("trial-uid", "default", "accounts", 1, "PostgreSQL", "18", "0 9 * * *", "UTC",
				300);
		return new RunEvidence(id, trial, "run-1", phase, "Fixture verdict", "2026-12-20T09:00:00Z",
				"2026-12-20T09:00:05Z", List.of(new CheckResult("count", phase, "Fixture check", 200)),
				Map.of("Restoring", 2000L), new RunEvidence.DataAge("2026-12-19T09:00:00Z", 86405));
	}

}
