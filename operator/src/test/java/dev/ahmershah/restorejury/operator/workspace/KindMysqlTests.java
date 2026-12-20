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
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RESTOREJURY_KIND_TEST", matches = "true")
class KindMysqlTests {

	private static final Duration TIMEOUT = Duration.ofMinutes(2);

	@TempDir
	Path directory;

	@Test
	void restoresMysqlDumpAndRunsReadOnlyChecks() throws Exception {
		Path backup = this.directory.resolve("mysql.sql");
		Files.writeString(backup, "CREATE TABLE accounts (id INT); INSERT INTO accounts VALUES (7);");
		String checksum = HexFormat.of()
			.formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(backup)));
		var source = new TrialSpec.BackupSource("backups", "fixture", checksum, "us-east-1", null, "reader");
		var trial = new TrialSpec(source, TrialSpec.Engine.MySQL, "8.4", null,
				List.of(new TrialSpec.SqlCheck("read", "SELECT id FROM accounts", "7"),
						new TrialSpec.SqlCheck("mismatch", "SELECT id FROM accounts", "8"),
						new TrialSpec.SqlCheck("write", "UPDATE accounts SET id=8", "")),
				600);
		TrialRun run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		run.getMetadata().setName("mysql-fixture");
		run.setSpec(new TrialRun.Spec("fixture", "uid", 1, trial));
		try (var client = new KubernetesClientBuilder().build()) {
			var restore = new MysqlRestore(client);
			try {
				restore.prepare(run, TIMEOUT);
				restore.stage(run, backup, TIMEOUT);
				restore.restore(run, TIMEOUT);
				restore.restore(run, TIMEOUT);
				assertEquals(List.of(Phase.Passed, Phase.Failed, Phase.Error),
						restore.check(run, TIMEOUT).stream().map(check -> check.phase()).toList());
				var pod = client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(MysqlPod.NAME);
				var result = new PodCommands(pod, MysqlPod.NAME).execute(TIMEOUT, "mysql", "--no-defaults",
						"--socket=/var/run/mysqld/mysqld.sock", "--user=root", "--skip-password", "--batch",
						"--skip-column-names", "--database=trial", "--execute=SELECT id FROM accounts");
				assertEquals(0, result.code());
				assertEquals("7", result.output().strip());
			}
			catch (Exception | AssertionError failure) {
				var resource = client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(MysqlPod.NAME);
				var pod = resource.get();
				if (pod != null) {
					System.err.println(pod.getStatus());
					try {
						System.err.println(resource.getLog());
					}
					catch (RuntimeException logFailure) {
						failure.addSuppressed(logFailure);
					}
				}
				client.v1()
					.events()
					.inNamespace(RunWorkspace.namespaceName(run))
					.list()
					.getItems()
					.forEach(event -> System.err.println(event.getReason() + ": " + event.getMessage()));
				throw failure;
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

}
