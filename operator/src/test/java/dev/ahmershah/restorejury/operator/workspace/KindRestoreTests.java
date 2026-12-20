package dev.ahmershah.restorejury.operator.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.Verdict;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RESTOREJURY_KIND_TEST", matches = "true")
class KindRestoreTests {

	private static final Duration TIMEOUT = Duration.ofMinutes(3);

	@TempDir
	Path directory;

	@Test
	void restoresAndRetriesInsideIsolatedPostgres() throws Exception {
		Path backup = this.directory.resolve("backup.sql");
		Files.writeString(backup, "CREATE TABLE accounts (id integer); INSERT INTO accounts VALUES (7);");
		TrialRun run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		run.getMetadata().setName("fixture");
		setSpec(run, backup);
		try (var client = new KubernetesClientBuilder().build()) {
			var restore = new PostgresRestore(client);
			try {
				restore.prepare(run, TIMEOUT);
				restore.stage(run, backup, TIMEOUT);
				restore.restore(run, TIMEOUT);
				restore.restore(run, TIMEOUT);
				var pod = client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(PostgresPod.NAME);
				var commands = new PodCommands(pod);
				var result = commands.execute(TIMEOUT, "psql", "-XAt", "-d", "trial", "-c", "SELECT id FROM accounts");
				assertEquals(0, result.code());
				assertEquals("7", result.output().strip());
				Path archive = this.directory.resolve("backup.dump");
				assertEquals(0, commands.execute(TIMEOUT, "pg_dump", "-Fc", "-f", "/tmp/backup.dump", "trial").code());
				pod.file("/tmp/backup.dump").copy(archive);
				setSpec(run, archive);
				restore.stage(run, archive, TIMEOUT);
				restore.restore(run, TIMEOUT);
				assertEquals("7",
						commands.execute(TIMEOUT, "psql", "-XAt", "-d", "trial", "-c", "SELECT id FROM accounts")
							.output()
							.strip());
				var checks = new PostgresChecks(client);
				assertEquals(Phase.Passed, Verdict.fromChecks(checks.run(run, TIMEOUT)).phase());
				var trial = run.getSpec().trial();
				var checked = new TrialSpec(trial.source(), trial.engine(), trial.engineVersion(), trial.schedule(),
						List.of(new TrialSpec.SqlCheck("reader", "SELECT current_user", "restorejury_check"),
								new TrialSpec.SqlCheck("mismatch", "SELECT id FROM accounts", "8"),
								new TrialSpec.SqlCheck("write", "UPDATE accounts SET id=8 RETURNING id", "8"),
								new TrialSpec.SqlCheck("timeout", "SELECT pg_sleep(6)", "")),
						trial.timeLimitSeconds());
				run.setSpec(new TrialRun.Spec("fixture", "fixture", 1, checked));
				assertEquals(List.of(Phase.Passed, Phase.Failed, Phase.Error, Phase.Error),
						checks.run(run, TIMEOUT).stream().map(resultCheck -> resultCheck.phase()).toList());
				assertEquals("7",
						commands.execute(TIMEOUT, "psql", "-XAt", "-d", "trial", "-c", "SELECT id FROM accounts")
							.output()
							.strip());
				Files.writeString(backup, "This is not valid SQL");
				setSpec(run, backup);
				restore.stage(run, backup, TIMEOUT);
				assertThrows(PostgresRestore.RestoreFailedException.class, () -> restore.restore(run, TIMEOUT));
			}
			finally {
				restore.cleanup(run);
				client.namespaces()
					.withName(RunWorkspace.namespaceName(run))
					.waitUntilCondition(Objects::isNull, TIMEOUT.toSeconds(), TimeUnit.SECONDS);
				assertTrue(restore.cleanup(run));
			}
		}
	}

	@Test
	void classifiesExhaustedDatabaseStorageAsAnInfrastructureError() throws Exception {
		Path backup = this.directory.resolve("full-disk.sql");
		Files.writeString(backup,
				"CREATE TABLE fill_disk AS SELECT md5(i::text) FROM generate_series(1,6000000) AS i;");
		TrialRun run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		run.getMetadata().setName("full-disk");
		setSpec(run, backup);
		try (var client = new KubernetesClientBuilder().build()) {
			var restore = new PostgresRestore(client);
			try {
				var pod = PostgresPod.manifest(run, RunWorkspace.namespaceName(run));
				var data = pod.getSpec()
					.getVolumes()
					.stream()
					.filter(volume -> "data".equals(volume.getName()))
					.findFirst()
					.orElseThrow()
					.getEmptyDir();
				data.setMedium("Memory");
				data.setSizeLimit(new Quantity("128Mi"));
				new DatabaseWorkspace(client, PostgresPod.NAME).prepare(run, pod, TIMEOUT);
				restore.stage(run, backup, TIMEOUT);
				assertThrowsExactly(java.io.IOException.class, () -> restore.restore(run, TIMEOUT));
			}
			finally {
				restore.cleanup(run);
				client.namespaces()
					.withName(RunWorkspace.namespaceName(run))
					.waitUntilCondition(Objects::isNull, TIMEOUT.toSeconds(), TimeUnit.SECONDS);
				assertTrue(restore.cleanup(run));
			}
		}
	}

	private void setSpec(TrialRun run, Path backup) throws Exception {
		String checksum = HexFormat.of()
			.formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(backup)));
		var source = new TrialSpec.BackupSource("backups", "fixture", checksum, "us-east-1", null, "fixture");
		var trial = new TrialSpec(source, TrialSpec.Engine.PostgreSQL, "18", null,
				List.of(new TrialSpec.SqlCheck("account", "SELECT id FROM accounts", "7")), 600);
		run.setSpec(new TrialRun.Spec("fixture", "fixture", 1, trial));
	}

}
