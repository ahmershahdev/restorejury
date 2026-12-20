package dev.ahmershah.restorejury.operator.workspace;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretList;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import io.fabric8.kubernetes.client.dsl.Resource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkspaceReadinessTests {

	@Test
	@SuppressWarnings("unchecked")
	void waitsForReadinessOrTerminalPodAndRejectsIntermediateStates() {
		var run = run();
		var client = mock(KubernetesClient.class);
		when(client.resource(any(HasMetadata.class))).thenAnswer(invocation -> {
			HasMetadata manifest = invocation.getArgument(0);
			NamespaceableResource<HasMetadata> resource = mock(NamespaceableResource.class);
			when(resource.create()).thenReturn(manifest);
			return resource;
		});
		MixedOperation<Pod, PodList, PodResource> pods = mock(MixedOperation.class);
		NonNamespaceOperation<Pod, PodList, PodResource> namespaced = mock(NonNamespaceOperation.class);
		var resource = mock(PodResource.class);
		when(client.pods()).thenReturn(pods);
		when(pods.inNamespace(RunWorkspace.namespaceName(run))).thenReturn(namespaced);
		when(namespaced.withName(PostgresPod.NAME)).thenReturn(resource);
		var ready = new PodBuilder().withNewStatus()
			.withPhase("Running")
			.addNewCondition()
			.withType("Ready")
			.withStatus("True")
			.endCondition()
			.endStatus()
			.build();
		when(resource.waitUntilCondition(any(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(invocation -> {
			Predicate<Pod> readyOrTerminal = invocation.getArgument(0);
			assertFalse(readyOrTerminal.test(null));
			assertFalse(readyOrTerminal.test(new PodBuilder().build()));
			assertFalse(readyOrTerminal.test(new PodBuilder().withNewStatus()
				.withPhase("Pending")
				.addNewCondition()
				.withType("Scheduled")
				.withStatus("True")
				.endCondition()
				.addNewCondition()
				.withType("Ready")
				.withStatus("False")
				.endCondition()
				.endStatus()
				.build()));
			assertTrue(readyOrTerminal.test(new PodBuilder().withNewStatus().withPhase("Failed").endStatus().build()));
			assertTrue(
					readyOrTerminal.test(new PodBuilder().withNewStatus().withPhase("Succeeded").endStatus().build()));
			assertTrue(readyOrTerminal.test(ready));
			return ready;
		});
		when(resource.isReady()).thenReturn(true);
		new DatabaseWorkspace(client, PostgresPod.NAME).prepare(run,
				PostgresPod.manifest(run, RunWorkspace.namespaceName(run)), Duration.ofSeconds(3));
		verify(resource).waitUntilCondition(any(), eq(3000L), eq(TimeUnit.MILLISECONDS));
	}

	@Test
	@SuppressWarnings("unchecked")
	void rejectsAbsentCredentialDataBeforeStartingBackupFetch() {
		var run = run();
		var client = mock(KubernetesClient.class);
		MixedOperation<Secret, SecretList, Resource<Secret>> secrets = mock(MixedOperation.class);
		NonNamespaceOperation<Secret, SecretList, Resource<Secret>> namespaced = mock(NonNamespaceOperation.class);
		Resource<Secret> resource = mock(Resource.class);
		var secret = mock(Secret.class);
		when(client.secrets()).thenReturn(secrets);
		when(secrets.inNamespace("default")).thenReturn(namespaced);
		when(namespaced.withName("reader")).thenReturn(resource);
		when(resource.require()).thenReturn(secret);
		when(secret.getData()).thenReturn(null);
		assertThrows(IllegalStateException.class,
				() -> new DatabaseWorkspace(client, PostgresPod.NAME).fetch(run, Duration.ofSeconds(1)));
	}

	private TrialRun run() {
		var run = new TrialRun();
		run.getMetadata().setNamespace("default");
		run.getMetadata().setUid(UUID.randomUUID().toString());
		var source = new TrialSpec.BackupSource("backups", "fixture", "a".repeat(64), "us-east-1", null, "reader");
		run.setSpec(new TrialRun.Spec("trial", "uid", 1,
				new TrialSpec(source, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300)));
		return run;
	}

}
