package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.reconcile.RestoreRejectedException;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.ContainerResource;
import io.fabric8.kubernetes.client.dsl.ExecWatch;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import io.fabric8.kubernetes.client.dsl.Resource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkspaceFailureTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(1);

	private static final PodCommands.Result OK = new PodCommands.Result(0, "", "");

	@TempDir
	Path directory;

	@Test
	void distinguishesInfrastructureFailuresFromRejectedBackups() {
		for (String error : List.of("No space left on device", "Disk quota exceeded", "connection to server")) {
			var run = run(TrialSpec.Engine.PostgreSQL, "18");
			var client = client(run, PostgresPod.NAME, OK, OK, OK, new PodCommands.Result(1, "", error));
			assertEquals(IOException.class,
					assertThrows(IOException.class, () -> new PostgresRestore(client).restore(run, TIMEOUT))
						.getClass());
		}
		var postgres = run(TrialSpec.Engine.PostgreSQL, "18");
		assertThrows(IOException.class,
				() -> new PostgresRestore(
						client(postgres, PostgresPod.NAME, new PodCommands.Result(1, "", "permission denied")))
					.restore(postgres, TIMEOUT));
		assertThrows(IOException.class,
				() -> new PostgresRestore(
						client(postgres, PostgresPod.NAME, OK, OK, OK, new PodCommands.Result(137, "", "terminated")))
					.restore(postgres, TIMEOUT));
		var mysql = run(TrialSpec.Engine.MySQL, "8.4");
		assertThrows(IOException.class,
				() -> new MysqlRestore(
						client(mysql, MysqlPod.NAME, OK, new PodCommands.Result(1, "", "ERROR 2006 connection lost")))
					.restore(mysql, TIMEOUT));
		assertThrows(IOException.class,
				() -> new MysqlRestore(client(mysql, MysqlPod.NAME, OK, new PodCommands.Result(137, "", "terminated")))
					.restore(mysql, TIMEOUT));
		assertThrows(RestoreRejectedException.class,
				() -> new MysqlRestore(
						client(mysql, MysqlPod.NAME, OK, new PodCommands.Result(1, "", "ERROR 1064 invalid SQL")))
					.restore(mysql, TIMEOUT));
		assertThrows(IOException.class,
				() -> new MysqlRestore(client(mysql, MysqlPod.NAME, new PodCommands.Result(1, "", "permission denied")))
					.restore(mysql, TIMEOUT));
	}

	@Test
	void distinguishesSqlCheckFailuresAndReaderSetupErrors() {
		var check = new TrialSpec.SqlCheck("count", "SELECT 2", "2");
		for (String state : List.of("22000", "23000", "42S02", "42S22")) {
			assertEquals(Phase.Failed,
					MysqlRestore.evaluate(check, new PodCommands.Result(1, "", "ERROR 1234 (" + state + ") failure"), 1)
						.phase());
		}
		assertEquals(Phase.Error,
				MysqlRestore.evaluate(check, new PodCommands.Result(1, "", "connection lost"), 1).phase());
		assertEquals(Phase.Error,
				MysqlRestore.evaluate(check, new PodCommands.Result(1, "", "ERROR 1 (42501) denied"), 1).phase());
		assertEquals(Phase.Passed, MysqlRestore.evaluate(check, new PodCommands.Result(0, "2", ""), 1).phase());
		assertEquals(Phase.Failed, MysqlRestore.evaluate(check, new PodCommands.Result(0, "3\n", ""), 1).phase());
		var postgres = run(TrialSpec.Engine.PostgreSQL, "18");
		assertThrows(IOException.class,
				() -> new PostgresChecks(client(postgres, PostgresPod.NAME, new PodCommands.Result(1, "", "denied")))
					.run(postgres, TIMEOUT));
		var mysql = run(TrialSpec.Engine.MySQL, "8.4");
		assertThrows(IOException.class,
				() -> new MysqlRestore(client(mysql, MysqlPod.NAME, new PodCommands.Result(1, "", "denied")))
					.check(mysql, TIMEOUT));
	}

	@Test
	void rejectsInvalidDatabaseVersionsAndUnstagedBackups() {
		assertThrows(IllegalArgumentException.class,
				() -> PostgresPod.manifest(run(TrialSpec.Engine.PostgreSQL, "18.1"), "fixture"));
		assertThrows(IllegalArgumentException.class,
				() -> MysqlPod.manifest(run(TrialSpec.Engine.MySQL, "latest"), "fixture"));
		var run = run(TrialSpec.Engine.PostgreSQL, "18");
		var client = client(run, PostgresPod.NAME, new PodCommands.Result(0, "wrong  backup.dump", ""));
		var pod = client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(PostgresPod.NAME);
		var file = this.directory.resolve("backup.dump");
		var workspace = new DatabaseWorkspace(client, PostgresPod.NAME);
		assertThrows(IOException.class, () -> workspace.stage(run, file, TIMEOUT));
		when(pod.file(DatabaseWorkspace.BACKUP_PATH).upload(file)).thenReturn(true);
		assertThrows(IOException.class, () -> workspace.stage(run, file, TIMEOUT));
		var rejected = client(run, PostgresPod.NAME, new PodCommands.Result(1, "", "unreadable"));
		when(rejected.pods()
			.inNamespace(RunWorkspace.namespaceName(run))
			.withName(PostgresPod.NAME)
			.file(DatabaseWorkspace.BACKUP_PATH)
			.upload(file)).thenReturn(true);
		assertThrows(IOException.class,
				() -> new DatabaseWorkspace(rejected, PostgresPod.NAME).stage(run, file, TIMEOUT));
	}

	@Test
	void capsSqlChecksAtTenSecondsAndPropagatesNonConflictCreateFailures() throws Exception {
		for (var engine : TrialSpec.Engine.values()) {
			var run = run(engine, engine == TrialSpec.Engine.PostgreSQL ? "18" : "8.4");
			var source = run.getSpec().trial().source();
			run.setSpec(new TrialRun.Spec("trial", "uid", 1,
					new TrialSpec(source, engine, run.getSpec().trial().engineVersion(), null,
							List.of(new TrialSpec.SqlCheck("count", "SELECT 2", "2")), 300)));
			String name = engine == TrialSpec.Engine.PostgreSQL ? PostgresPod.NAME : MysqlPod.NAME;
			for (Duration timeout : List.of(Duration.ofSeconds(1), Duration.ofSeconds(20))) {
				var client = client(run, name, OK, new PodCommands.Result(0, "2", ""));
				var checks = engine == TrialSpec.Engine.PostgreSQL ? new PostgresRestore(client).check(run, timeout)
						: new MysqlRestore(client).check(run, timeout);
				assertEquals(Phase.Passed, checks.getFirst().phase());
			}
		}
		@SuppressWarnings("unchecked")
		Resource<Namespace> resource = mock(Resource.class);
		when(resource.create()).thenThrow(new KubernetesClientException("permission denied", 403, null));
		assertThrows(KubernetesClientException.class, () -> RunWorkspace.createIfAbsent(resource));
	}

	@Test
	void boundsOutputAndHandlesCommandCancellation() throws Exception {
		var pod = mock(PodResource.class);
		var container = mock(ContainerResource.class, RETURNS_SELF);
		when(pod.inContainer(anyString())).thenReturn(container);
		var watch = mock(ExecWatch.class);
		when(container.exec(any(String[].class))).thenReturn(watch);
		when(container.writingOutput(any(OutputStream.class))).thenAnswer(invocation -> {
			OutputStream output = invocation.getArgument(0);
			output.write('a');
			output.write(new byte[65536]);
			output.write('b');
			return container;
		});
		when(watch.exitCode()).thenReturn(CompletableFuture.completedFuture(0));
		var commands = new PodCommands(pod);
		assertEquals(65536, commands.execute(TIMEOUT, "fixture").output().length());
		when(watch.exitCode()).thenReturn(CompletableFuture.failedFuture(new IOException("closed")));
		assertThrows(IOException.class, () -> commands.execute(TIMEOUT, "fixture"));
		when(watch.exitCode()).thenReturn(new CompletableFuture<>());
		assertThrows(IOException.class, () -> commands.execute(Duration.ZERO, "fixture"));
		Thread.currentThread().interrupt();
		try {
			assertEquals("Database command interrupted",
					assertThrows(IOException.class, () -> commands.execute(TIMEOUT, "fixture")).getMessage());
			assertTrue(Thread.currentThread().isInterrupted());
		}
		finally {
			Thread.interrupted();
		}
		verify(watch, org.mockito.Mockito.times(4)).close();
	}

	@SuppressWarnings("unchecked")
	private KubernetesClient client(TrialRun run, String name, PodCommands.Result... results) {
		var client = mock(KubernetesClient.class);
		MixedOperation<Pod, PodList, PodResource> pods = mock(MixedOperation.class);
		NonNamespaceOperation<Pod, PodList, PodResource> namespaced = mock(NonNamespaceOperation.class);
		var pod = mock(PodResource.class, RETURNS_DEEP_STUBS);
		when(client.pods()).thenReturn(pods);
		when(pods.inNamespace(RunWorkspace.namespaceName(run))).thenReturn(namespaced);
		when(namespaced.withName(name)).thenReturn(pod);
		var container = mock(ContainerResource.class, RETURNS_SELF);
		when(pod.inContainer(name)).thenReturn(container);
		var queue = new ArrayDeque<>(List.of(results));
		when(container.writingOutput(any(OutputStream.class))).thenAnswer(invocation -> {
			invocation.<OutputStream>getArgument(0).write(queue.getFirst().output().getBytes(StandardCharsets.UTF_8));
			return container;
		});
		when(container.writingError(any(OutputStream.class))).thenAnswer(invocation -> {
			invocation.<OutputStream>getArgument(0).write(queue.getFirst().error().getBytes(StandardCharsets.UTF_8));
			return container;
		});
		when(container.exec(any(String[].class))).thenAnswer(invocation -> {
			var watch = mock(ExecWatch.class);
			when(watch.exitCode()).thenReturn(CompletableFuture.completedFuture(queue.removeFirst().code()));
			return watch;
		});
		return client;
	}

	private TrialRun run(TrialSpec.Engine engine, String version) {
		var run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		run.getMetadata().setNamespace("fixture");
		var source = new TrialSpec.BackupSource("backups", "fixture.sql", "a".repeat(64), "us-east-1", null, "reader");
		run.setSpec(new TrialRun.Spec("trial", "uid", 1, new TrialSpec(source, engine, version, null, List.of(), 300)));
		return run;
	}

}
