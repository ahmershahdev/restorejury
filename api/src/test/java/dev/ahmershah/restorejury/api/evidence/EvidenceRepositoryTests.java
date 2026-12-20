package dev.ahmershah.restorejury.api.evidence;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import dev.ahmershah.restorejury.api.ApiApplication;
import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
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

	private static EvidenceVerifier verifier;

	private static JdbcClient jdbc;

	private static TransactionTemplate transactions;

	private static RunEvidence legacy;

	@BeforeAll
	static void migrate() {
		var dataSource = new PGSimpleDataSource();
		dataSource.setUrl(postgres.getJdbcUrl());
		dataSource.setUser(postgres.getUsername());
		dataSource.setPassword(postgres.getPassword());
		Flyway.configure().dataSource(dataSource).target("2").load().migrate();
		jdbc = JdbcClient.create(dataSource);
		var json = JsonMapper.builder().build();
		legacy = evidence(UUID.randomUUID(), Phase.Passed);
		jdbc.sql("""
				INSERT INTO run_evidence (run_id, trial_uid, namespace, trial_name, verdict, finished_at, payload)
				VALUES (:id, :uid, :namespace, :name, :verdict, CAST(:finished AS timestamptz), CAST(:payload AS jsonb))
				""")
			.param("id", legacy.id())
			.param("uid", legacy.trial().uid())
			.param("namespace", legacy.trial().namespace())
			.param("name", legacy.trial().name())
			.param("verdict", legacy.verdict().name())
			.param("finished", legacy.finishedAt())
			.param("payload", json.writeValueAsString(legacy))
			.update();
		Flyway.configure().dataSource(dataSource).load().migrate();
		var manager = new DataSourceTransactionManager(dataSource);
		transactions = new TransactionTemplate(manager);
		repository = new EvidenceRepository(jdbc, json, manager);
		verifier = new EvidenceVerifier(jdbc);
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
			var distinct = executor
				.invokeAll(List.<Callable<Boolean>>of(() -> repository.save(evidence(UUID.randomUUID(), Phase.Passed)),
						() -> repository.save(evidence(UUID.randomUUID(), Phase.Error)),
						() -> repository.save(evidence(UUID.randomUUID(), Phase.Failed))));
			for (var outcome : distinct) {
				assertTrue(outcome.get());
			}
		}
		assertEquals(evidence, repository.find(evidence.id()).orElseThrow());
		assertTrue(verifier.verify().valid());
	}

	@Test
	void backfillsExistingEvidenceAndVerifiesFromTheCommandLine() {
		assertEquals(legacy, repository.find(legacy.id()).orElseThrow());
		assertTrue(verifier.verify().valid());
		assertEquals(0,
				ApiApplication.verify("--spring.datasource.url=" + postgres.getJdbcUrl(),
						"--spring.datasource.username=" + postgres.getUsername(),
						"--spring.datasource.password=" + postgres.getPassword(), "--spring.main.banner-mode=off",
						"--logging.level.root=WARN"));
	}

	@Test
	void detectsPayloadMetadataAndTailTampering() {
		transactions.executeWithoutResult(transaction -> {
			RunEvidence original = evidence(UUID.randomUUID(), Phase.Passed);
			repository.save(original);
			assertTrue(verifier.verify().valid());
			jdbc.sql(
					"UPDATE run_evidence SET payload = jsonb_set(payload, '{reason}', to_jsonb(CAST(:reason AS text))) WHERE run_id = :id")
				.param("reason", "changed")
				.param("id", original.id())
				.update();
			assertFalse(verifier.verify().valid());
			jdbc.sql("UPDATE run_evidence SET payload = CAST(:payload AS jsonb) WHERE run_id = :id")
				.param("payload", JsonMapper.builder().build().writeValueAsString(original))
				.param("id", original.id())
				.update();
			assertTrue(verifier.verify().valid());
			jdbc.sql("UPDATE run_evidence SET verdict = 'Failed' WHERE run_id = :id")
				.param("id", original.id())
				.update();
			assertFalse(verifier.verify().valid());
			jdbc.sql("UPDATE run_evidence SET verdict = 'Passed' WHERE run_id = :id")
				.param("id", original.id())
				.update();
			assertTrue(verifier.verify().valid());
			jdbc.sql("DELETE FROM run_evidence WHERE run_id = :id").param("id", original.id()).update();
			assertFalse(verifier.verify().valid());
			transaction.setRollbackOnly();
		});
		assertTrue(verifier.verify().valid());
	}

	static RunEvidence evidence(UUID id, Phase phase) {
		var trial = new RunEvidence.Trial("trial-uid", "default", "accounts", 1, "PostgreSQL", "18", "0 9 * * *", "UTC",
				300);
		return new RunEvidence(id, trial, "run-1", phase, "Fixture verdict", "2026-12-20T09:00:00Z",
				"2026-12-20T09:00:05Z", List.of(new CheckResult("count", phase, "Fixture check", 200)),
				Map.of("Restoring", 2000L), new RunEvidence.DataAge("2026-12-19T09:00:00Z", 86405));
	}

}
