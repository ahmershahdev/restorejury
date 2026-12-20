package dev.ahmershah.restorejury.operator.workspace;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Duration;
import java.io.IOException;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.api.model.NamespaceList;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import io.fabric8.kubernetes.api.model.LabelSelectorRequirementBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true, https = false)
class RunWorkspaceTests {

	KubernetesClient client;

	@Test
	void createsAnIsolatedWorkspacePerRun() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		var actual = this.client.namespaces().withName(namespace).require();
		assertEquals(run.getMetadata().getUid(), actual.getMetadata().getLabels().get(RunWorkspace.RUN_UID));
		assertEquals("restricted", actual.getMetadata().getLabels().get("pod-security.kubernetes.io/enforce"));
		var policy = this.client.network()
			.v1()
			.networkPolicies()
			.inNamespace(namespace)
			.withName("default-deny")
			.require()
			.getSpec();
		assertEquals(Set.of("Ingress", "Egress"), Set.copyOf(policy.getPolicyTypes()));
		assertTrue(policy.getEgress().isEmpty());
		assertTrue(policy.getIngress().isEmpty());
		assertTrue(policy.getPodSelector().getMatchLabels().isEmpty());
		assertNotNull(this.client.resourceQuotas().inNamespace(namespace).withName("trial-limits").get());
		assertNotNull(
				this.client.persistentVolumeClaims().inNamespace(namespace).withName(RunWorkspace.CLAIM_NAME).get());
		assertEquals(namespace, workspace.open(run));
		assertNotEquals(namespace, workspace.open(run()));
	}

	@Test
	void rejectsAnUnownedNamespace() {
		TrialRun run = run();
		String namespace = RunWorkspace.namespaceName(run);
		this.client.resource(new NamespaceBuilder().withNewMetadata().withName(namespace).endMetadata().build())
			.create();
		assertThrows(IllegalStateException.class, () -> new RunWorkspace(this.client).open(run));
		assertThrows(IllegalStateException.class, () -> new RunWorkspace(this.client).close(run));
		assertNotNull(this.client.namespaces().withName(namespace).get());
		assertTrue(this.client.network().v1().networkPolicies().inNamespace(namespace).list().getItems().isEmpty());
	}

	@Test
	void deletesOnlyTheRunWorkspaceAndCanRepeatCleanup() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		workspace.open(run);
		TrialRun other = run();
		String otherNamespace = workspace.open(other);
		assertTrue(workspace.close(run));
		assertTrue(workspace.close(run));
		assertNotNull(this.client.namespaces().withName(otherNamespace).get());
	}

	@Test
	void rejectsANamespaceWithAnAlteredDenyPolicy() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		this.client.network().v1().networkPolicies().inNamespace(namespace).withName("default-deny").edit(policy -> {
			policy.getSpec().setPolicyTypes(List.of("Ingress"));
			return policy;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
	}

	@Test
	void rejectsAlteredNamespaceSecurityAndResourceQuota() {
		TrialRun run = run();
		var workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		this.client.resourceQuotas().inNamespace(namespace).withName("trial-limits").edit(quota -> {
			quota.getSpec().getHard().put("pods", new Quantity("10"));
			return quota;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
		this.client.namespaces().withName(namespace).edit(value -> {
			value.getMetadata().getLabels().put("pod-security.kubernetes.io/enforce", "baseline");
			return value;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
	}

	@Test
	void rejectsNonemptyDenyPolicySelectorsAndRules() {
		for (int mutation = 0; mutation < 4; mutation++) {
			TrialRun run = run();
			var workspace = new RunWorkspace(this.client);
			String namespace = workspace.open(run);
			int selected = mutation;
			this.client.network()
				.v1()
				.networkPolicies()
				.inNamespace(namespace)
				.withName("default-deny")
				.edit(policy -> {
					var spec = policy.getSpec();
					switch (selected) {
						case 0 -> spec.getPodSelector().setMatchLabels(Map.of("app", "fixture"));
						case 1 -> spec.getPodSelector()
							.setMatchExpressions(List.of(new LabelSelectorRequirementBuilder().withKey("app")
								.withOperator("Exists")
								.build()));
						case 2 -> spec.setIngress(List.of(new NetworkPolicyIngressRuleBuilder().build()));
						case 3 -> spec.setEgress(List.of(new NetworkPolicyEgressRuleBuilder().build()));
						default -> throw new IllegalStateException();
					}
					return policy;
				});
			assertThrows(IllegalStateException.class, () -> workspace.open(run));
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void waitsForTerminatingNamespaceAndRejectsReopeningIt() {
		TrialRun run = run();
		var client = mock(KubernetesClient.class);
		var namespace = new NamespaceBuilder().withNewMetadata()
			.withName(RunWorkspace.namespaceName(run))
			.withLabels(Map.of(RunWorkspace.RUN_UID, run.getMetadata().getUid(), "pod-security.kubernetes.io/enforce",
					"restricted"))
			.withDeletionTimestamp("2026-12-20T00:00:00Z")
			.endMetadata()
			.build();
		NamespaceableResource<Namespace> resource = mock(NamespaceableResource.class);
		NonNamespaceOperation<Namespace, NamespaceList, Resource<Namespace>> namespaces = mock(
				NonNamespaceOperation.class);
		when(client.namespaces()).thenReturn(namespaces);
		when(namespaces.withName(namespace.getMetadata().getName())).thenReturn(resource);
		when(client.resource(any(Namespace.class))).thenReturn(resource);
		when(resource.create()).thenThrow(new KubernetesClientException("already exists", 409, null));
		when(resource.require()).thenReturn(namespace);
		when(resource.get()).thenReturn(namespace);
		var workspace = new RunWorkspace(client);
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
		assertFalse(workspace.close(run));
	}

	@Test
	void rejectsUnownedOrTerminatedDatabasePodsBeforeRestoring() {
		for (String phase : List.of("Failed", "Succeeded", "unowned")) {
			TrialRun run = run();
			String namespace = new RunWorkspace(this.client).open(run);
			var pod = new PodBuilder().withNewMetadata()
				.withName(PostgresPod.NAME)
				.withNamespace(namespace)
				.withLabels(
						Map.of(RunWorkspace.RUN_UID, phase.equals("unowned") ? "other" : run.getMetadata().getUid()))
				.endMetadata()
				.withNewStatus()
				.withPhase(phase)
				.endStatus()
				.build();
			this.client.resource(pod).create();
			assertThrows(IllegalStateException.class, () -> new DatabaseWorkspace(this.client, PostgresPod.NAME)
				.prepare(run, pod, Duration.ofSeconds(5)));
		}
	}

	@Test
	void rejectsMissingCredentialsAndExpiredTemporaryCredentialsFetch() throws Exception {
		TrialRun run = run();
		run.getMetadata().setNamespace("default");
		var source = new TrialSpec.BackupSource("backups", "fixture", "a".repeat(64), "us-east-1", null, "reader");
		run.setSpec(new TrialRun.Spec("trial", "uid", 1,
				new TrialSpec(source, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300)));
		var secret = new SecretBuilder().withNewMetadata()
			.withName("reader")
			.withNamespace("default")
			.endMetadata()
			.withData(Map.of("AWS_ACCESS_KEY_ID", "Zml4dHVyZQ=="))
			.build();
		this.client.resource(secret).create();
		var workspace = new DatabaseWorkspace(this.client, PostgresPod.NAME);
		assertThrows(IllegalStateException.class, () -> workspace.fetch(run, Duration.ofSeconds(1)));
		this.client.secrets().inNamespace("default").withName("reader").edit(value -> {
			value.getData()
				.putAll(Map.of("AWS_SECRET_ACCESS_KEY", "Zml4dHVyZQ==", "AWS_SESSION_TOKEN", "Zml4dHVyZQ=="));
			return value;
		});
		assertThrows(IOException.class, () -> workspace.fetch(run, Duration.ZERO));
	}

	private TrialRun run() {
		TrialRun run = new TrialRun();
		run.getMetadata().setName("trial");
		run.getMetadata().setUid(UUID.randomUUID().toString());
		return run;
	}

}
